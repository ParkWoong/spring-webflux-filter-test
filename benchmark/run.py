"""Local HTTP benchmark for the WebFilter logging modes. Build the jar first."""

import argparse
import concurrent.futures
import http.client
import json
import os
import statistics
import subprocess
import threading
import time
import uuid
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
JAR = ROOT / "target" / "spring-webflux-filter-test-1.0.0.jar"
HOST = "127.0.0.1"
PORT = int(os.environ.get("BENCHMARK_PORT", "28173"))
THREAD = threading.local()


def connection():
    if not hasattr(THREAD, "connection"):
        THREAD.connection = http.client.HTTPConnection(HOST, PORT, timeout=20)
    return THREAD.connection


def get(path):
    conn = connection()
    try:
        conn.request("GET", path)
        response = conn.getresponse()
        data = response.read()
    except (OSError, http.client.HTTPException):
        conn.close()
        del THREAD.connection
        raise
    if response.status != 200:
        raise RuntimeError(f"GET {path}: {response.status}: {data[:200]}")
    return json.loads(data)


def post(transaction_id, body):
    conn = connection()
    start = time.perf_counter_ns()
    conn.request("POST", "/sample", body, {
        "Content-Type": "text/plain; charset=utf-8", "transaction_id": transaction_id,
    })
    response = conn.getresponse()
    received = response.read()
    elapsed_ms = (time.perf_counter_ns() - start) / 1_000_000
    return transaction_id, elapsed_ms, response.status, received == body


def percentile(values, n):
    values = sorted(values)
    return round(values[min(len(values) - 1, int((len(values) - 1) * n))], 2)


def execute(mode, delay_ms, size, requests, warmup, concurrency, repetition):
    log = ROOT / "target" / f"benchmark-{mode}-{delay_ms}-{size}-{repetition}.log"
    command = [os.environ.get("BENCHMARK_JAVA", "java"), "-jar", str(JAR),
               "--spring.profiles.active=benchmark", f"--server.port={PORT}",
               f"--benchmark.logging-mode={mode}", f"--benchmark.db-delay-ms={delay_ms}",
               "--logging.level.io.github.parkwoong.gateway.filter.HistoryLogger=ERROR",
               "--logging.level.org.springframework=WARN"]
    with log.open("w") as stream:
        process = subprocess.Popen(command, cwd=ROOT, stdout=stream, stderr=subprocess.STDOUT)
        try:
            for _ in range(100):
                if process.poll() is not None:
                    raise RuntimeError(f"Server exited: {log}")
                try:
                    get("/benchmark/metrics")
                    break
                except (ConnectionError, OSError, http.client.HTTPException):
                    time.sleep(0.1)
            else:
                raise RuntimeError(f"Server startup timed out: {log}")

            body = b"x" * size
            with concurrent.futures.ThreadPoolExecutor(max_workers=concurrency) as pool:
                warmup_transaction_ids = [f"w-{uuid.uuid4().hex}" for _ in range(warmup)]
                list(pool.map(lambda transaction_id: post(transaction_id, body), warmup_transaction_ids))
                if mode in ("sync", "async"):
                    deadline = time.monotonic() + 20
                    while get("/benchmark/metrics")["saved"] < warmup:
                        if time.monotonic() > deadline:
                            raise RuntimeError("Warmup logs were not saved")
                        time.sleep(0.05)

                transaction_ids = [f"t-{uuid.uuid4().hex}" for _ in range(requests)]
                start = time.perf_counter()
                outcomes = list(pool.map(lambda transaction_id: post(transaction_id, body), transaction_ids))
                client_end = time.perf_counter()
                snapshot = get("/benchmark/metrics")

                if mode in ("sync", "async"):
                    deadline = time.monotonic() + 30
                    while snapshot["saved"] + snapshot["failed"] < warmup + requests:
                        if time.monotonic() > deadline:
                            break
                        time.sleep(0.05)
                        snapshot = get("/benchmark/metrics")
                drain_end = time.perf_counter()
                recorded_transaction_ids = set(get("/benchmark/transaction-transaction_ids")) if mode in ("sync", "async") else set()

            latencies = [result[1] for result in outcomes]
            return {
                "mode": mode, "delay_ms": delay_ms, "body_bytes": size,
                "requests": requests, "concurrency": concurrency, "repetition": repetition,
                "client_seconds": round(client_end - start, 3),
                "drain_seconds": round(drain_end - client_end, 3),
                "rps": round(requests / (client_end - start), 1),
                "p50_ms": percentile(latencies, .5), "p95_ms": percentile(latencies, .95),
                "p99_ms": percentile(latencies, .99),
                "mean_ms": round(statistics.mean(latencies), 2),
                "http_ok": sum(result[2] == 200 for result in outcomes),
                "body_exact": sum(result[3] for result in outcomes),
                "transaction_ids_matched": len(set(transaction_ids) & recorded_transaction_ids),
                "metrics": snapshot, "log": str(log),
            }
        finally:
            process.terminate()
            try:
                process.wait(timeout=5)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--modes", nargs="+", default=["off", "capture", "sync", "async"])
    parser.add_argument("--delay-ms", type=int, default=20)
    parser.add_argument("--size", type=int, default=512)
    parser.add_argument("--requests", type=int, default=500)
    parser.add_argument("--warmup", type=int, default=100)
    parser.add_argument("--concurrency", type=int, default=32)
    parser.add_argument("--repeats", type=int, default=3)
    parser.add_argument("--output", default="target/benchmark-results.jsonl")
    args = parser.parse_args()
    output = ROOT / args.output
    output.parent.mkdir(parents=True, exist_ok=True)
    with output.open("w") as result_file:
        for repetition in range(args.repeats):
            for mode in args.modes:
                result = execute(mode, args.delay_ms, args.size, args.requests,
                                 args.warmup, args.concurrency, repetition + 1)
                result_file.write(json.dumps(result) + "\n")
                result_file.flush()
                print(json.dumps(result), flush=True)
    print(f"Results: {output}")


if __name__ == "__main__":
    main()
