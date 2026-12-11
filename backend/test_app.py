import pytest
from fastapi.testclient import TestClient

from app import (
    _build_schedule_from_nika,
    _extract_nika_json,
    _norm_time,
    _pick_active_period,
    _resolve_class_id,
    app,
)


SAMPLE_NIKA = {
    "SCHOOL_NAME": "МАОУ СОШ № 19",
    "EXPORT_DATE": "10.12.2026",
    "EXPORT_TIME": "15:26:31",
    "CLASSES": {"000": "1а", "036": "9а", "044": "11б"},
    "SUBJECTS": {"000": "Русский", "007": "Ин.яз.", "010": "Информатика"},
    "TEACHERS": {"001": "Иванова А.П.", "002": "Петров В.С."},
    "ROOMS": {"010": "108", "020": "30", "021": "31"},
    "PERIODS": {
        "4": {"b": "01.01.2025", "e": "31.12.2030", "name": "Текущий"}
    },
    "LESSON_TIMES": {
        "1": ["8:30", "9:10"],
        "2": ["9:20", "10:00"],
        "3": ["10:15", "10:55"],
    },
    "CLASS_SCHEDULE": {
        "4": {
            "036": {
                "101": {"s": ["000"], "t": ["001"], "r": ["010"]},
                "103": {"s": ["007", "007"], "t": ["001", "002"], "r": ["020", "021"]},
            },
            "000": {
                "201": {"s": ["010"], "t": ["002"], "r": ["010"]},
            },
        }
    },
}


def test_01_norm_time_pads_single_digit_hour():
    assert _norm_time("8:30") == "08:30"


def test_02_norm_time_keeps_two_digit_hour():
    assert _norm_time("10:15") == "10:15"


def test_03_norm_time_handles_invalid_format():
    assert _norm_time("noon") == "noon"


def test_04_extract_nika_json_parses_js_var():
    js = '// comment\nvar NIKA={"SCHOOL_NAME":"Test","CLASSES":{}};'
    assert _extract_nika_json(js)["SCHOOL_NAME"] == "Test"


def test_05_extract_nika_json_raises_without_marker():
    with pytest.raises(ValueError):
        _extract_nika_json("console.log(123);")


def test_06_pick_active_period_matches_date_range():
    assert _pick_active_period(SAMPLE_NIKA) == "4"


def test_07_resolve_class_id_by_exact_name():
    assert _resolve_class_id(SAMPLE_NIKA, "9а") == "036"


def test_08_resolve_class_id_case_insensitive():
    assert _resolve_class_id(SAMPLE_NIKA, "9А") == "036"


def test_09_resolve_class_id_by_id():
    assert _resolve_class_id(SAMPLE_NIKA, "044") == "044"


def test_10_resolve_class_id_default_returns_first():
    assert _resolve_class_id(SAMPLE_NIKA, "default") == "000"


def test_11_resolve_class_id_unknown_raises_404():
    from fastapi import HTTPException
    with pytest.raises(HTTPException) as exc:
        _resolve_class_id(SAMPLE_NIKA, "99я")
    assert exc.value.status_code == 404


def test_12_build_schedule_deduplicates_split_group_subjects():
    res = _build_schedule_from_nika(SAMPLE_NIKA, "9а", "live")
    monday = res.days["1"]
    assert len(monday) == 2
    assert monday[0].start == "08:30"
    assert monday[1].subject == "Ин.яз."
    assert monday[1].room == "30 / 31"
    assert monday[1].teacher == "Иванова А.П. / Петров В.С."


def test_13_health_endpoint_returns_ok():
    client = TestClient(app)
    resp = client.get("/health")
    assert resp.status_code == 200
    assert resp.json()["status"] == "ok"


def test_14_classes_endpoint_with_mocked_cache(monkeypatch):
    async def fake_get_nika():
        return SAMPLE_NIKA, "live"

    monkeypatch.setattr("app.cache.get_nika", fake_get_nika)
    client = TestClient(app)
    resp = client.get("/api/classes")
    assert resp.status_code == 200
    names = [c["name"] for c in resp.json()]
    assert names == ["1а", "9а", "11б"]


def test_15_schedule_endpoint_with_mocked_cache(monkeypatch):
    async def fake_get_nika():
        return SAMPLE_NIKA, "live"

    monkeypatch.setattr("app.cache.get_nika", fake_get_nika)
    client = TestClient(app)
    resp = client.get("/api/schedule?group=1а&horizon=14")
    assert resp.status_code == 200
    data = resp.json()
    assert data["group"] == "1а"
    assert data["days"]["2"][0]["subject"] == "Информатика"
    assert len(data["upcoming_days"]) == 14


def test_16_upcoming_days_applies_class_exchange_cancellation_and_replacement():
    from datetime import date
    nika_with_exchange = {
        **SAMPLE_NIKA,
        "CLASS_EXCHANGE": {
            "036": {
                "14.12.2026": {
                    "1": {"s": "F"},
                    "3": {"s": ["010"], "t": ["002"], "r": ["010"]},
                }
            }
        },
    }
    res = _build_schedule_from_nika(
        nika_with_exchange,
        "9а",
        "live",
        horizon_days=7,
        start_date=date(2026, 12, 14),
    )
    day0 = res.upcoming_days[0]
    assert day0.has_changes is True
    assert day0.lessons[0].is_canceled is True
    assert day0.lessons[1].subject == "Информатика"
    assert day0.lessons[1].is_changed is True


@pytest.mark.parametrize(
    "hour,minute",
    [(h, m) for h in range(24) for m in (0, 5, 10, 15, 20, 25, 30, 35, 40, 45, 50, 55)],
)
def test_17_norm_time_all_hours_and_5min_steps(hour, minute):
    assert _norm_time(f"{hour}:{minute:02d}") == f"{hour:02d}:{minute:02d}"


@pytest.mark.parametrize("horizon", list(range(1, 32)))
def test_18_horizon_returns_exact_number_of_days(horizon):
    res = _build_schedule_from_nika(SAMPLE_NIKA, "9а", "live", horizon_days=horizon)
    assert len(res.upcoming_days) == horizon


@pytest.mark.parametrize(
    "query,expected_id",
    [
        ("1а", "000"),
        ("1А", "000"),
        ("000", "000"),
        ("9а", "036"),
        ("9А", "036"),
        ("036", "036"),
        ("11б", "044"),
        ("11Б", "044"),
        ("044", "044"),
        ("default", "000"),
    ],
)
def test_19_class_resolution_variants(query, expected_id):
    assert _resolve_class_id(SAMPLE_NIKA, query) == expected_id
