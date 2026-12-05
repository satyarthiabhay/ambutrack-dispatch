import http from "k6/http";
import { check } from "k6";

const api = __ENV.API_URL || "http://localhost:8080";
const ambulanceId = __ENV.AMBULANCE_ID;
const driverToken = __ENV.DRIVER_TOKEN;

export const options = {
  scenarios: {
    pings: {
      executor: "constant-arrival-rate",
      rate: Number(__ENV.PINGS_PER_SECOND || 10),
      timeUnit: "1s",
      duration: __ENV.DURATION || "30s",
      preAllocatedVUs: 5,
      maxVUs: 100,
    },
  },
};

export default function () {
  if (!ambulanceId || !driverToken) {
    throw new Error("Set AMBULANCE_ID and DRIVER_TOKEN before running the script");
  }

  const timestamp = new Date().toISOString();
  const ping = http.post(
    `${api}/v1/ambulances/${ambulanceId}/pings`,
    JSON.stringify([{
      lat: 12.9716,
      lon: 77.5946,
      speedKmh: 20,
      heading: 90,
      timestamp,
    }]),
    {
      headers: {
        Authorization: `Bearer ${driverToken}`,
        "Content-Type": "application/json",
      },
    },
  );
  check(ping, { "ping accepted": (response) => response.status === 202 });

  const emergency = http.post(
    `${api}/v1/emergencies`,
    JSON.stringify({
      lat: 12.9716,
      lon: 77.5946,
      patientCount: 1,
      requiredCapability: "BLS",
      notes: "synthetic load-test emergency",
    }),
    {
      headers: {
        "Content-Type": "application/json",
        "Idempotency-Key": `${__VU}-${__ITER}-${timestamp}`,
      },
    },
  );
  check(emergency, { "emergency created": (response) => response.status === 201 });
}
