from pathlib import Path

from pydantic_settings import BaseSettings, SettingsConfigDict
from sqlalchemy import URL, create_engine, text

BACKEND_DIR = Path(__file__).resolve().parents[2]


class Settings(BaseSettings):
    model_config = SettingsConfigDict(
        env_file=BACKEND_DIR / ".env", env_ignore_empty=True, extra="ignore"
    )
    database_url: str | None = None
    cors_origins: list[str] = ["http://localhost:3000", "http://127.0.0.1:3000"]


def make_engine(settings: Settings | None = None):
    settings = settings or Settings()
    url = settings.database_url or URL.create(
        "sqlite+pysqlite", database=str(BACKEND_DIR / "signalscout.db")
    )
    return create_engine(url, pool_pre_ping=True)


def check_database() -> None:
    engine = make_engine()
    try:
        with engine.connect() as connection:
            connection.execute(text("SELECT 1")).scalar_one()
            if engine.dialect.name == "postgresql":
                connection.execute(text("SELECT PostGIS_Version()")).scalar_one()
    finally:
        engine.dispose()


if __name__ == "__main__":
    check_database()
    print("Database check passed")
