from __future__ import annotations

import asyncio
import json
import logging
import os
import re
from contextlib import asynccontextmanager
from datetime import date, datetime, timedelta, timezone
from typing import Any, Dict, List, Optional
from urllib.parse import urljoin

import httpx
from fastapi import FastAPI, HTTPException, Query
from pydantic import BaseModel

logging.basicConfig(level=logging.INFO, format="%(asctime)s [%(levelname)s] %(message)s")
logger = logging.getLogger("schedule-backend")

SOURCE_URL = os.getenv("SCHEDULE_SOURCE_URL", "https://raspisanie.nikasoft.ru/36214012.html").strip()
POLL_INTERVAL_SECONDS = int(os.getenv("POLL_INTERVAL_SECONDS", "900"))
DEFAULT_TIMEZONE = os.getenv("SCHEDULE_TIMEZONE", "Europe/Moscow")

NIKA_SCRIPT_RE = re.compile(r"""src=["'](/static/public/[^"']+\.js)["']""")
WEEKDAY_SHORT = ["Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс"]


class ClassInfo(BaseModel):
    id: str
    name: str


class LessonItem(BaseModel):
    index: int
    subject: str
    teacher: str = ""
    room: str = ""
    start: str  # HH:MM
    end: str    # HH:MM
    is_changed: bool = False
    is_canceled: bool = False


class UpcomingDay(BaseModel):
    date: str        # YYYY-MM-DD
    display_date: str  # DD.MM
    weekday: int     # 1..7
    weekday_short: str
    has_changes: bool = False
    lessons: List[LessonItem]


class ScheduleResponse(BaseModel):
    group: str
    school_name: str = ""
    export_datetime: str = ""
    timezone: str
    updated_at: str
    source_status: str  # "live" | "cached"
    source_url: str
    days: Dict[str, List[LessonItem]]  # "1".."7" (ISO weekday)
    upcoming_days: List[UpcomingDay] = []


def _norm_time(raw: str) -> str:
    parts = raw.strip().split(":")
    if len(parts) != 2:
        return raw.strip()
    return f"{int(parts[0]):02d}:{int(parts[1]):02d}"


def _extract_nika_json(js_text: str) -> Dict[str, Any]:
    marker = "var NIKA="
    idx = js_text.find(marker)
    if idx == -1:
        raise ValueError("NIKA variable not found in JS payload")
    raw = js_text[idx + len(marker):].strip()
    if raw.endswith(";"):
        raw = raw[:-1].strip()
    return json.loads(raw)


def _pick_active_period(nika: Dict[str, Any], target_date: Optional[date] = None) -> str:
    class_schedule = nika.get("CLASS_SCHEDULE", {})
    if not class_schedule:
        raise ValueError("CLASS_SCHEDULE is empty")
    periods = nika.get("PERIODS", {})
    today = target_date or datetime.now().date()
    for pid, pinfo in periods.items():
        if pid not in class_schedule:
            continue
        try:
            b = datetime.strptime(pinfo["b"], "%d.%m.%Y").date()
            e = datetime.strptime(pinfo["e"], "%d.%m.%Y").date()
            if b <= today <= e:
                return pid
        except Exception:
            continue
    return next(iter(class_schedule.keys()))


def _resolve_class_id(nika: Dict[str, Any], group_query: str) -> str:
    classes: Dict[str, str] = nika.get("CLASSES", {})
    if not classes:
        raise ValueError("CLASSES is empty")
    q = group_query.strip().lower()
    if q in classes:
        return q
    for cid, cname in classes.items():
        if cname.strip().lower() == q:
            return cid
    if q in ("default", ""):
        return next(iter(classes.keys()))
    for cid, cname in classes.items():
        if q in cname.strip().lower():
            return cid
    raise HTTPException(status_code=404, detail=f"Class '{group_query}' not found")


def _slot_to_lesson(
    lesson_idx: int,
    slot_val: Dict[str, Any],
    nika: Dict[str, Any],
    is_changed: bool = False,
) -> Optional[LessonItem]:
    lesson_times: Dict[str, List[str]] = nika.get("LESSON_TIMES", {})
    times = lesson_times.get(str(lesson_idx))
    if not times or len(times) < 2:
        return None

    if slot_val.get("s") == "F":
        return LessonItem(
            index=lesson_idx,
            subject="Урок отменён",
            start=_norm_time(times[0]),
            end=_norm_time(times[1]),
            is_changed=True,
            is_canceled=True,
        )

    subjects: Dict[str, str] = nika.get("SUBJECTS", {})
    teachers: Dict[str, str] = nika.get("TEACHERS", {})
    rooms: Dict[str, str] = nika.get("ROOMS", {})

    subj_names = [subjects.get(sid, sid) for sid in slot_val.get("s", []) if sid]
    teacher_names = [teachers.get(tid, tid).strip() for tid in slot_val.get("t", []) if tid]
    room_names = [rooms.get(rid, rid).strip() for rid in slot_val.get("r", []) if rid]

    return LessonItem(
        index=lesson_idx,
        subject=" / ".join(dict.fromkeys(subj_names)) or "Урок",
        teacher=" / ".join(dict.fromkeys(t for t in teacher_names if t)),
        room=" / ".join(dict.fromkeys(r for r in room_names if r)),
        start=_norm_time(times[0]),
        end=_norm_time(times[1]),
        is_changed=is_changed,
        is_canceled=False,
    )


def _build_schedule_from_nika(
    nika: Dict[str, Any],
    group_query: str,
    source_status: str,
    horizon_days: int = 14,
    start_date: Optional[date] = None,
) -> ScheduleResponse:
    cid = _resolve_class_id(nika, group_query)
    classes: Dict[str, str] = nika.get("CLASSES", {})
    period_id = _pick_active_period(nika, target_date=start_date)
    raw_class_sched: Dict[str, Dict[str, Any]] = (
        nika.get("CLASS_SCHEDULE", {}).get(period_id, {}).get(cid, {})
    )

    days: Dict[str, List[LessonItem]] = {str(d): [] for d in range(1, 8)}
    for slot_key, slot_val in raw_class_sched.items():
        try:
            slot_num = int(slot_key)
        except ValueError:
            continue
        day_num = slot_num // 100
        lesson_idx = slot_num % 100
        if not (1 <= day_num <= 7):
            continue
        lesson = _slot_to_lesson(lesson_idx, slot_val, nika)
        if lesson is not None:
            days[str(day_num)].append(lesson)

    for d in days:
        days[d].sort(key=lambda x: x.index)

    base_date = start_date or datetime.now().date()
    class_exchanges: Dict[str, Dict[str, Dict[str, Any]]] = nika.get("CLASS_EXCHANGE", {}).get(cid, {})
    upcoming: List[UpcomingDay] = []
    for offset in range(max(1, min(horizon_days, 31))):
        cur_date = base_date + timedelta(days=offset)
        wd = cur_date.isoweekday()
        date_key = cur_date.strftime("%d.%m.%Y")
        day_exchanges = class_exchanges.get(date_key, {})

        by_idx: Dict[int, LessonItem] = {
            lesson.index: lesson.model_copy() for lesson in days.get(str(wd), [])
        }
        has_changes = False
        for ex_idx_str, ex_val in day_exchanges.items():
            try:
                ex_idx = int(ex_idx_str)
            except ValueError:
                continue
            updated_lesson = _slot_to_lesson(ex_idx, ex_val, nika, is_changed=True)
            if updated_lesson is not None:
                by_idx[ex_idx] = updated_lesson
                has_changes = True

        upcoming.append(
            UpcomingDay(
                date=cur_date.isoformat(),
                display_date=cur_date.strftime("%d.%m"),
                weekday=wd,
                weekday_short=WEEKDAY_SHORT[wd - 1],
                has_changes=has_changes,
                lessons=sorted(by_idx.values(), key=lambda x: x.index),
            )
        )

    export_dt = f"{nika.get('EXPORT_DATE', '')} {nika.get('EXPORT_TIME', '')}".strip()
    return ScheduleResponse(
        group=classes.get(cid, group_query),
        school_name=nika.get("SCHOOL_NAME", ""),
        export_datetime=export_dt,
        timezone=DEFAULT_TIMEZONE,
        updated_at=datetime.now(timezone.utc).isoformat(),
        source_status=source_status,
        source_url=SOURCE_URL,
        days=days,
        upcoming_days=upcoming,
    )


class NikaCache:
    def __init__(self) -> None:
        self._nika: Optional[Dict[str, Any]] = None
        self._status: str = "live"
        self._lock = asyncio.Lock()

    async def refresh(self) -> Dict[str, Any]:
        try:
            async with httpx.AsyncClient(timeout=20.0, follow_redirects=True) as client:
                html_resp = await client.get(SOURCE_URL, headers={"User-Agent": "ScheduleWidgetBot/1.0"})
                html_resp.raise_for_status()
                match = NIKA_SCRIPT_RE.search(html_resp.text)
                if not match:
                    raise ValueError("Nikasoft data JS script link not found in HTML")
                js_url = urljoin(SOURCE_URL, match.group(1))
                js_resp = await client.get(js_url, headers={"User-Agent": "ScheduleWidgetBot/1.0"})
                js_resp.raise_for_status()
                parsed = _extract_nika_json(js_resp.text)

            async with self._lock:
                self._nika = parsed
                self._status = "live"
            logger.info("Refreshed Nikasoft data from %s", js_url)
            return parsed
        except Exception as exc:
            logger.warning("Failed to refresh Nikasoft data: %s", exc)
            async with self._lock:
                if self._nika is not None:
                    self._status = "cached"
                    return self._nika
            raise HTTPException(status_code=502, detail=f"Upstream schedule fetch failed: {exc}")

    async def get_nika(self) -> tuple[Dict[str, Any], str]:
        async with self._lock:
            if self._nika is not None:
                return self._nika, self._status
        parsed = await self.refresh()
        return parsed, "live"


cache = NikaCache()


async def _poll_loop() -> None:
    while True:
        try:
            await cache.refresh()
        except Exception:
            pass
        await asyncio.sleep(POLL_INTERVAL_SECONDS)


@asynccontextmanager
async def lifespan(_: FastAPI):
    task = asyncio.create_task(_poll_loop())
    try:
        yield
    finally:
        task.cancel()


app = FastAPI(title="Nikasoft Schedule Backend", version="1.2.0", lifespan=lifespan)


@app.get("/health")
async def health():
    return {
        "status": "ok",
        "source_url": SOURCE_URL,
        "poll_interval_seconds": POLL_INTERVAL_SECONDS,
    }


@app.get("/api/classes", response_model=List[ClassInfo])
async def list_classes():
    nika, _ = await cache.get_nika()
    classes: Dict[str, str] = nika.get("CLASSES", {})
    return [ClassInfo(id=cid, name=cname) for cid, cname in sorted(classes.items(), key=lambda kv: kv[0])]


@app.get("/api/schedule", response_model=ScheduleResponse)
async def get_schedule(
    group: str = Query(default="default"),
    horizon: int = Query(default=14, ge=1, le=31),
):
    nika, status = await cache.get_nika()
    return _build_schedule_from_nika(nika, group_query=group, source_status=status, horizon_days=horizon)


@app.post("/api/refresh", response_model=ScheduleResponse)
async def force_refresh(
    group: str = Query(default="default"),
    horizon: int = Query(default=14, ge=1, le=31),
):
    nika = await cache.refresh()
    return _build_schedule_from_nika(nika, group_query=group, source_status="live", horizon_days=horizon)
