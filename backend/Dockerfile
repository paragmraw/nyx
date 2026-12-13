FROM python:3.12-slim

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    PIP_NO_CACHE_DIR=1 \
    ENVIRONMENT=production \
    MIGRATE_ON_START=0 \
    PORT=8000

WORKDIR /service

COPY requirements.txt ./
RUN pip install --no-cache-dir -r requirements.txt \
    && addgroup --system app \
    && adduser --system --ingroup app app

COPY --chown=app:app app ./app
COPY --chown=app:app alembic ./alembic
COPY --chown=app:app alembic.ini ./alembic.ini

USER app
EXPOSE 8000

# Railway runs `preDeployCommand` once per deployment (see railway IaC), so migrations do not race
# across replicas. MIGRATE_ON_START=1 is a fallback for uploads that do not use a pre-deploy step;
# Alembic takes a PostgreSQL advisory lock, so concurrent starts are still safe.
CMD exec sh -c 'if [ "${MIGRATE_ON_START:-0}" = "1" ]; then python -m alembic upgrade head; fi; exec uvicorn app.main:app --host 0.0.0.0 --port ${PORT:-8000} --proxy-headers --forwarded-allow-ips="*" --no-access-log --ws-ping-interval 20 --ws-ping-timeout 20 --ws-max-size 65536 --limit-concurrency 500 --timeout-graceful-shutdown 20'
