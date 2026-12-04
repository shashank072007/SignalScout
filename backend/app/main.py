from contextlib import asynccontextmanager
import logging

from fastapi import FastAPI, Request
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import JSONResponse
from sqlalchemy.exc import SQLAlchemyError

from app.api.connectivity import router
from app.database.models import Base
from app.database.session import Settings, make_engine

logger = logging.getLogger("uvicorn.error")


def create_app(settings: Settings | None = None) -> FastAPI:
    settings = settings or Settings()

    @asynccontextmanager
    async def lifespan(application):
        engine = make_engine(settings)
        try:
            Base.metadata.create_all(engine)
            application.state.engine = engine
            yield
        finally:
            engine.dispose()

    application = FastAPI(title="SignalScout", version="1.0.0", lifespan=lifespan)
    application.add_middleware(CORSMiddleware, allow_origins=settings.cors_origins,
                               allow_methods=["GET", "POST"], allow_headers=["Content-Type", "If-None-Match"],
                               expose_headers=["ETag"])
    application.include_router(router)
    application.add_api_route("/health", health, methods=["GET"])
    application.add_exception_handler(SQLAlchemyError, database_error)
    return application


async def health() -> dict[str, str]:
    return {"status": "ok"}


async def database_error(request: Request, exc: SQLAlchemyError):
    logger.error("Database operation failed for %s (%s)", request.url.path, type(exc).__name__)
    return JSONResponse(status_code=503, content={"detail": "Database unavailable"})


app = create_app()
