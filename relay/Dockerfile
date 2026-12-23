FROM python:3.12-slim
WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY main.py .
RUN useradd --create-home --uid 10001 relay
USER relay
EXPOSE 8000
CMD ["uvicorn", "main:app_factory", "--factory", "--host", "0.0.0.0", "--port", "8000", "--workers", "1", "--ws-max-size", "2048", "--ws-max-queue", "4", "--ws-ping-interval", "10", "--ws-ping-timeout", "10", "--no-access-log"]
