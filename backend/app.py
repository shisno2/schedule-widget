from __future__ import annotations

import asyncio
import logging
import os
from contextlib import asynccontextmanager
from datetime import datetime, timezone
from typing import Dict, List, Optional

import httpx
from bs4 import BeautifulSoup
from fastapi import FastAPI, Query
from pydantic import BaseModel

logging.basicConfig(level=logging.INFO, format="%(asctime)s [%(levelname)s] %(message)s")
logger = logging.getLogger("schedule-backend")

SOURCE_URL = os.getenv("SCHEDULE_SOURCE_URL", "").strip()
POLL_INTERVAL_SECONDS = int(os.getenv("POLL_INTERVAL_SECONDS", "900"))
DEFAULT_TIMEZONE = os.getenv("SCHEDULE_TIMEZONE", "Europe/Moscow")


class LessonItem(BaseModel):
    index: int
    subject: str
    teacher: str = ""
    room: str = ""
    start: str  # HH:MM
    end: str    # HH:MM


class ScheduleResponse(BaseModel):
    group: str
    timezone: str
    updated_at: str
    source_status: str  # "live" | "cached" | "sample"
    source_url: str
    days: Dict[str, List[LessonItem]]  # "1".."7" (ISO weekday)


def _sample_schedule(group: str) -> ScheduleResponse:
    now_iso = datetime.now(timezone.utc).isoformat()
    sample_lessons = [
        LessonItem(index=1, subject="Математика", teacher="Иванова А.П.", room="204", start="08:30", end="09:15"),
        LessonItem(index=2, subject="Физика", teacher="Петров В.С.", room="310", start="09:25", end="10:10"),
        LessonItem(index=3, subject="Информатика", teacher="Сидоров Д.А.", room="108", start="10:30", end="11:15"),
        LessonItem(index=4, subject="Русский язык", teacher="Кузнецова Е.М.", room="212", start="11:35", end="12:20"),
        LessonItem(index=5, subject="Английский язык", teacher="Смирнова О.И.", room="115", start="12:30", end="13:15"),
        LessonItem(index=6, subject="История", teacher="Волков Н.К.", room="305", start="13:25", end="14:10"),
    ]
    days = {str(d): sample_lessons for d in range(1, 6)}
    days["6"] = sample_lessons[:4]
    days["7"] = []
    return ScheduleResponse(
        group=group,
        timezone=DEFAULT_TIMEZONE,
        updated_at=now_iso,
        source_status="sample",
        source_url=SOURCE_URL,
        days=days,
    )


def parse_schedule_html(html: str, group: str, source_url: str) -> ScheduleResponse:
    """
    Base HTML parser adapter.
    Expects either table rows or structured blocks on the target site;
    customize selectors once the exact target URL/HTML is provided.
    """
    soup = BeautifulSoup(html, "html.parser")
    # Generic table fallback: looks for rows with time range (HH:MM-HH:MM) and subject
    parsed_days: Dict[str, List[LessonItem]] = {str(d): [] for d in range(1, 8)}
    tables = soup.find_all("table")
    for day_idx, table in enumerate(tables[:6], start=1):
        rows = table.find_all("tr")
        lesson_num = 1
        for row in rows:
            cells = [c.get_text(strip=True) for c in row.find_all(["td", "th"])]
            if len(cells) >= 2 and ":" in cells[0]:
                times = cells[0].replace("–", "-").split("-")
                if len(times) == 2:
                    start, end = times[0].strip()[:5], times[1].strip()[:5]
                    subject = cells[1]
                    room = cells[2] if len(cells) > 2 else ""
                    teacher = cells[3] if len(cells) > 3 else ""
                    if subject:
                        parsed_days[str(day_idx)].append(
                            LessonItem(
                                index=lesson_num,
                                subject=subject,
                                teacher=teacher,
                                room=room,
                                start=start,
                                end=end,
                            )
                        )
                        lesson_num += 1

    has_any = any(parsed_days.values())
    if not has_any:
        raise ValueError("No schedule rows matched generic parser selectors")

    return ScheduleResponse(
        group=group,
        timezone=DEFAULT_TIMEZONE,
        updated_at=datetime.now(timezone.utc).isoformat(),
        source_status="live",
        source_url=source_url,
        days=parsed_days,
    )


class ScheduleCache:
    def __init__(self) -> None:
        self._data: Dict[str, ScheduleResponse] = {}
        self._lock = asyncio.Lock()

    async def refresh(self, group: str = "default") -> ScheduleResponse:
        if not SOURCE_URL:
            async with self._lock:
                self._data[group] = _sample_schedule(group)
                return self._data[group]

        try:
            async with httpx.AsyncClient(timeout=20.0, follow_redirects=True) as client:
                resp = await client.get(SOURCE_URL, headers={"User-Agent": "ScheduleWidgetBot/1.0"})
                resp.raise_for_status()
            parsed = parse_schedule_html(resp.text, group=group, source_url=SOURCE_URL)
            async with self._lock:
                self._data[group] = parsed
            logger.info("Schedule refreshed from %s for group=%s", SOURCE_URL, group)
            return parsed
        except Exception as exc:
            logger.warning("Failed to refresh schedule from %s: %s", SOURCE_URL, exc)
            async with self._lock:
                if group in self._data:
                    cached = self._data[group].model_copy(update={"source_status": "cached"})
                    self._data[group] = cached
                    return cached
                sample = _sample_schedule(group)
                self._data[group] = sample
                return sample

    async def get(self, group: str = "default") -> ScheduleResponse:
        async with self._lock:
            existing = self._data.get(group)
        if existing is not None:
            return existing
        return await self.refresh(group=group)


cache = ScheduleCache()


async def _poll_loop() -> None:
    while True:
        await cache.refresh("default")
        await asyncio.sleep(POLL_INTERVAL_SECONDS)


@asynccontextmanager
async def lifespan(_: FastAPI):
    task = asyncio.create_task(_poll_loop())
    try:
        yield
    finally:
        task.cancel()


app = FastAPI(title="Schedule Widget Backend", version="1.0.0", lifespan=lifespan)


@app.get("/health")
async def health():
    return {
        "status": "ok",
        "source_url_configured": bool(SOURCE_URL),
        "poll_interval_seconds": POLL_INTERVAL_SECONDS,
    }


@app.get("/api/schedule", response_model=ScheduleResponse)
async def get_schedule(group: str = Query(default="default")):
    return await cache.get(group=group)


@app.post("/api/refresh", response_model=ScheduleResponse)
async def force_refresh(group: str = Query(default="default")):
    return await cache.refresh(group=group)
