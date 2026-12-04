from sqlalchemy import Float, Integer, String
from sqlalchemy.orm import DeclarativeBase, Mapped, mapped_column


class Base(DeclarativeBase):
    pass


class Observation(Base):
    __tablename__ = "observations"

    id: Mapped[str] = mapped_column(String(36), primary_key=True)
    latitude: Mapped[float] = mapped_column(Float, index=True)
    longitude: Mapped[float] = mapped_column(Float, index=True)
    operator: Mapped[str] = mapped_column(String(80), index=True)
    technology: Mapped[str] = mapped_column(String(24))
    dbm: Mapped[int | None] = mapped_column(Integer)
    download_mbps: Mapped[float | None]
    upload_mbps: Mapped[float | None]
    accuracy_m: Mapped[float]
    observed_at: Mapped[str] = mapped_column(String(35), index=True)
    source: Mapped[str] = mapped_column(String(24), default="device")
