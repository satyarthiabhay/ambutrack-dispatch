import json
import os
import subprocess
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid


api = os.environ.get("API_URL", "http://localhost:8080").rstrip("/")


def request_json(url, payload=None, headers=None, timeout=15):
    body = None if payload is None else json.dumps(payload).encode("utf-8")
    request = urllib.request.Request(url, data=body, headers=headers or {})
    with urllib.request.urlopen(request, timeout=timeout) as response:
        content = response.read()
        return response.status, json.loads(content) if content else None


def main():
    compose_environment = os.environ.copy()
    compose_environment["SPRING_PROFILES_ACTIVE"] = "dev"
    subprocess.run(
        ["docker", "compose", "--profile", "sim", "up", "--build", "-d"],
        check=True,
        env=compose_environment,
    )
    try:
        deadline = time.monotonic() + 120
        while time.monotonic() < deadline:
            try:
                status, _ = request_json(f"{api}/actuator/health", timeout=3)
                if status == 200:
                    break
            except (urllib.error.URLError, TimeoutError):
                time.sleep(2)
        else:
            raise RuntimeError("API did not become healthy within 120 seconds")

        status, emergency = request_json(
            f"{api}/v1/emergencies",
            {
                "lat": 12.9716,
                "lon": 77.5946,
                "patientCount": 1,
                "requiredCapability": "BLS",
                "notes": "synthetic smoke-test chest pain",
            },
            {
                "Content-Type": "application/json",
                "Idempotency-Key": str(uuid.uuid4()),
            },
        )
        if status != 201:
            raise RuntimeError(f"Emergency creation returned HTTP {status}")

        stream_url = (
            f"{api}/v1/trips/{emergency['tripId']}/stream?"
            + urllib.parse.urlencode({"token": emergency["trackingToken"]})
        )
        request = urllib.request.Request(
            stream_url, headers={"Accept": "text/event-stream"}
        )
        with urllib.request.urlopen(request, timeout=90) as stream:
            event_name = ""
            for raw_line in stream:
                line = raw_line.decode("utf-8").strip()
                if line.startswith("event:"):
                    event_name = line[6:].strip()
                elif line.startswith("data:") and event_name == "location":
                    location = json.loads(line[5:].strip())
                    print(
                        "Smoke test passed: received a live location event for "
                        f"trip {emergency['tripId']} from ambulance "
                        f"{location['ambulanceId']}."
                    )
                    return
        raise RuntimeError("SSE stream closed before receiving a location event")
    finally:
        subprocess.run(
            ["docker", "compose", "--profile", "sim", "stop", "simulator"],
            check=False,
        )


if __name__ == "__main__":
    main()
