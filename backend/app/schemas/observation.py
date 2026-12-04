from datetime import UTC, datetime, timedelta
from uuid import UUID

from pydantic import BaseModel, ConfigDict, Field, field_validator


class ObservationIn(BaseModel):
    model_config = ConfigDict(extra="forbid", str_strip_whitespace=True)
    id: UUID
    latitude: float = Field(ge=-90, le=90)
    longitude: float = Field(ge=-180, le=180)
    operator: str = Field(min_length=1, max_length=80)
    technology: str = Field(min_length=1, max_length=24)
    dbm: int | None = Field(default=None, ge=-160, le=-20)
    download_mbps: float | None = Field(default=None, ge=0, le=10000)
    upload_mbps: float | None = Field(default=None, ge=0, le=10000)
    accuracy_m: float = Field(gt=0, le=500)
    observed_at: datetime

    @field_validator("observed_at")
    @classmethod
    def validate_time(cls, value: datetime) -> datetime:
        if value.tzinfo is None:
            raise ValueError("Timestamp must include a timezone")
        value = value.astimezone(UTC)
        now = datetime.now(UTC)
        if not now - timedelta(days=90) <= value <= now + timedelta(minutes=5):
            raise ValueError("Timestamp must be within the supported collection window")
        return value
