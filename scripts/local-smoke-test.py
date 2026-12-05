#!/usr/bin/env python3
"""Exercise the local-profile caller-to-driver happy path using only the stdlib."""

import json
import os
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid


BASE_URL = os.environ.get("AMBUTRACK_URL", "http://localhost:8080").rstrip("/")


def request(method, path, body=None, token=None, headers=None, timeout=10):
    request_headers = {"Accept": "application/json"}
    request_headers.update(headers or {})
    if token:
        request_headers["Authorization"] = f"Bearer {token}"
    data = None
    if body is not None:
        request_headers["Content-Type"] = "application/json"
        data = json.dumps(body).encode("utf-8")
    req = urllib.request.Request(
        BASE_URL + path, data=data, headers=request_headers, method=method
    )
    try:
        with urllib.request.urlopen(req, timeout=timeout) as response:
            raw = response.read()
            return response.status, json.loads(raw) if raw else None
    except urllib.error.HTTPError as error:
        raw = error.read()
        detail = raw.decode("utf-8", errors="replace")
        raise RuntimeError(f"{method} {path} returned {error.code}: {detail}") from error


def login(username, password, role):
    _, response = request(
        "POST",
        "/v1/auth/login",
        {"username": username, "password": password, "role": role},
    )
    return response["accessToken"]


def main():
    caller_name = "smoke-caller-" + uuid.uuid4().hex[:8]
    request("POST", "/v1/auth/register", {
        "username": caller_name,
        "password": "smoke-pass-123",
        "role": "CALLER",
    })
    caller_token = login(caller_name, "smoke-pass-123", "CALLER")
    driver_token = login("demo-driver", "demo123", "DRIVER")
    dispatcher_token = login("demo-dispatcher", "demo123", "DISPATCHER")

    status, emergency = request(
        "POST",
        "/v1/emergencies",
        {
            "lat": 12.9716,
            "lon": 77.5946,
            "severity": "CRITICAL",
            "patientCount": 1,
            "requiredCapability": "ALS",
            "notes": "Local smoke test emergency",
        },
        caller_token,
        {"Idempotency-Key": str(uuid.uuid4())},
    )
    if status != 201:
        raise RuntimeError(f"Emergency creation returned {status}")
    trip_id = emergency["tripId"]

    deadline = time.monotonic() + 16
    offer = None
    while time.monotonic() < deadline:
        try:
            _, offer = request("GET", "/v1/offers/mine", token=driver_token, timeout=3)
        except RuntimeError as error:
            if "returned 204" not in str(error):
                raise
        if offer:
            break
        time.sleep(0.25)
    if not offer:
        raise RuntimeError("The demo driver did not receive an offer within 16 seconds")
    if offer["tripId"] != trip_id:
        raise RuntimeError("The demo driver received an offer for a different trip")

    request("POST", f"/v1/offers/{offer['offerId']}/accept", token=driver_token)
    for next_status in (
        "EN_ROUTE_TO_PATIENT",
        "ON_SCENE",
        "TRANSPORTING",
        "AT_HOSPITAL",
        "COMPLETED",
    ):
        request(
            "POST",
            f"/v1/trips/{trip_id}/status",
            {"status": next_status},
            driver_token,
        )

    query = urllib.parse.urlencode({"status": "COMPLETED"})
    _, completed = request(
        "GET",
        f"/v1/trips?{query}",
        token=dispatcher_token,
    )
    if not any(item["tripId"] == trip_id for item in completed):
        raise RuntimeError("The dispatcher trip list did not show the completed trip")
    print(f"PASS: caller {caller_name} created and completed trip {trip_id}")


if __name__ == "__main__":
    try:
        main()
    except Exception as error:
        raise SystemExit(f"FAIL: {error}")
