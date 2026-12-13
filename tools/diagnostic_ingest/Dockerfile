FROM python:3.12-slim-bookworm
WORKDIR /srv/reader-diagnostics
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1
COPY tools/diagnostic_ingest/requirements.txt tools/diagnostic_ingest/
RUN python -m pip install --no-cache-dir --only-binary=:all: --requirement tools/diagnostic_ingest/requirements.txt
COPY tools/diagnostic_ingest/service.py tools/diagnostic_ingest/
COPY app/src/main/assets/diagnostics_contract.json app/src/main/assets/diagnostics_contract.json
USER 65532:65532
EXPOSE 8080
CMD ["python","tools/diagnostic_ingest/service.py","serve"]
