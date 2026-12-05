"use strict";

const CENTER = [12.9716, 77.5946];
const DRIVER_TOKEN_PLACEHOLDER = "00000000-0000-0000-0000-000000000001";
const TERMINAL_TRIP_STATUSES = new Set(["COMPLETED", "CANCELLED"]);
const ETA_TRIP_STATUSES = new Set(["EN_ROUTE_TO_PATIENT", "TRANSPORTING"]);
const ARRIVED_TRIP_STATUSES = new Set(["ON_SCENE", "AT_HOSPITAL"]);
const STATUS_COLORS = {
  AVAILABLE: "#168a5b",
  OFFERED: "#dc8a22",
  ASSIGNED: "#3479c7",
  STALE: "#84959a",
  OFFLINE: "#647a80",
};

const ui = {
  authMessage: document.getElementById("auth-message"),
  dispatcherMessage: document.getElementById("dispatcher-message"),
  driverMessage: document.getElementById("driver-message"),
  callerMessage: document.getElementById("caller-message"),
  tripRows: document.getElementById("trip-rows"),
  timelineList: document.getElementById("timeline-list"),
  timelineTripLabel: document.getElementById("timeline-trip-label"),
  driverAmbulance: document.getElementById("driver-ambulance"),
  offerCard: document.getElementById("offer-card"),
  offerTripId: document.getElementById("offer-trip-id"),
  offerPickup: document.getElementById("offer-pickup"),
  offerCountdown: document.getElementById("offer-countdown"),
  driverNoOffer: document.getElementById("driver-no-offer"),
  driverActiveTrip: document.getElementById("driver-active-trip"),
  callerStatus: document.getElementById("caller-status"),
  callerEta: document.getElementById("caller-eta"),
  callerTripId: document.getElementById("caller-trip-id"),
  callerAmbulance: document.getElementById("caller-ambulance"),
  callerCapability: document.getElementById("caller-capability"),
  callerTriage: document.getElementById("caller-triage"),
  pickupCoordinate: document.getElementById("pickup-coordinate"),
};

let dispatcherToken = null;
let driverToken = null;
let selectedAmbulanceId = "";
let fleetMap = null;
let callerMap = null;
let callerPickup = { lat: CENTER[0], lon: CENTER[1] };
let pickupMarker = null;
let callerAmbulanceMarker = null;
let callerAmbulancePath = [];
let callerPathPolyline = null;
let callerStream = null;
let callerTripId = null;
let callerTripStatus = null;
let callerEtaSeconds = null;
let callerRequiredCapability = null;
let callerReconnectPending = false;
let activeOffer = null;
let activeDriverTripId = null;
const fleetMarkers = new Map();

function setText(target, value) {
  target.textContent = value == null ? "" : String(value);
}

function setNotice(target, message, kind) {
  setText(target, message);
  target.dataset.kind = kind || "info";
}

async function request(path, options) {
  const settings = options || {};
  const headers = new Headers(settings.headers || {});
  if (settings.token) {
    headers.set("Authorization", `Bearer ${settings.token}`);
  }
  if (settings.body !== undefined) {
    headers.set("Content-Type", "application/json");
  }

  const response = await fetch(path, {
    method: settings.method || "GET",
    headers,
    body: settings.body === undefined ? undefined : JSON.stringify(settings.body),
  });
  if (response.status === 204) {
    return { status: response.status, data: null };
  }

  const responseText = await response.text();
  let data = null;
  if (responseText) {
    try {
      data = JSON.parse(responseText);
    } catch {
      data = { detail: responseText };
    }
  }
  if (!response.ok) {
    throw new Error(
      (data && (data.detail || data.title)) || `Request failed with HTTP ${response.status}`,
    );
  }
  return { status: response.status, data };
}

async function requestDevToken(role, ambulanceId) {
  const body = { role };
  if (ambulanceId) {
    body.ambulanceId = ambulanceId;
  }
  const result = await request("/dev/token", { method: "POST", body });
  return result.data.accessToken;
}

function initializeMaps() {
  if (!window.L) {
    setNotice(ui.authMessage, "Leaflet did not load from its CDN; map features are unavailable.", "error");
    return;
  }

  fleetMap = L.map("fleet-map").setView(CENTER, 13);
  callerMap = L.map("caller-map").setView(CENTER, 13);
  for (const map of [fleetMap, callerMap]) {
    L.tileLayer("https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png", {
      maxZoom: 19,
      attribution: "&copy; OpenStreetMap contributors",
    }).addTo(map);
  }

  pickupMarker = L.circleMarker(CENTER, {
    color: "#ffffff",
    fillColor: "#087e78",
    fillOpacity: 1,
    radius: 8,
    weight: 3,
  }).addTo(callerMap);
  callerPathPolyline = L.polyline([], {
    color: "#3479c7",
    opacity: 0.8,
    weight: 4,
  }).addTo(callerMap);
  callerMap.on("click", (event) => {
    callerPickup = { lat: event.latlng.lat, lon: event.latlng.lng };
    pickupMarker.setLatLng(event.latlng);
    setText(
      ui.pickupCoordinate,
      `${callerPickup.lat.toFixed(5)}, ${callerPickup.lon.toFixed(5)}`,
    );
  });
}

function popupContent(title, details) {
  const container = document.createElement("div");
  const heading = document.createElement("strong");
  heading.textContent = title;
  container.append(heading);
  const line = document.createElement("div");
  line.textContent = details;
  container.append(line);
  return container;
}

function updateFleetMarkers(positions) {
  if (!fleetMap) {
    return;
  }
  const currentIds = new Set();
  for (const position of positions) {
    const id = String(position.ambulanceId);
    currentIds.add(id);
    const color = STATUS_COLORS[position.status] || STATUS_COLORS.OFFLINE;
    let marker = fleetMarkers.get(id);
    if (!marker) {
      marker = L.circleMarker([position.lat, position.lon], {
        color: "#ffffff",
        fillColor: color,
        fillOpacity: 0.95,
        radius: 8,
        weight: 2,
      }).addTo(fleetMap);
      fleetMarkers.set(id, marker);
    } else {
      marker.setLatLng([position.lat, position.lon]);
      marker.setStyle({ fillColor: color });
    }
    marker.bindPopup(popupContent(`Ambulance ${id.slice(0, 8)}`, position.status));
  }
  for (const [id, marker] of fleetMarkers) {
    if (!currentIds.has(id)) {
      marker.remove();
      fleetMarkers.delete(id);
    }
  }
}

function updateAmbulanceOptions(positions) {
  const previousSelection = selectedAmbulanceId;
  const options = document.createDocumentFragment();
  const placeholder = document.createElement("option");
  placeholder.value = "";
  placeholder.textContent = positions.length ? "Choose an ambulance" : "No fleet positions yet";
  options.append(placeholder);

  for (const position of positions) {
    const option = document.createElement("option");
    option.value = String(position.ambulanceId);
    option.textContent = `${String(position.ambulanceId).slice(0, 8)} · ${position.status}`;
    options.append(option);
  }
  ui.driverAmbulance.replaceChildren(options);

  const hasPrevious = positions.some(
    (position) => String(position.ambulanceId) === previousSelection,
  );
  selectedAmbulanceId = hasPrevious
    ? previousSelection
    : positions.length
      ? String(positions[0].ambulanceId)
      : "";
  ui.driverAmbulance.value = selectedAmbulanceId;
  if (selectedAmbulanceId !== previousSelection) {
    void selectDriverAmbulance(selectedAmbulanceId);
  }
}

async function refreshFleet() {
  if (!dispatcherToken || !fleetMap) {
    return;
  }
  try {
    const bounds = fleetMap.getBounds();
    const bbox = [
      bounds.getWest(),
      bounds.getSouth(),
      bounds.getEast(),
      bounds.getNorth(),
    ].join(",");
    const result = await request(`/v1/fleet?bbox=${encodeURIComponent(bbox)}`, {
      token: dispatcherToken,
    });
    updateFleetMarkers(result.data);
    updateAmbulanceOptions(result.data);
  } catch (error) {
    setNotice(ui.dispatcherMessage, `Fleet refresh failed: ${error.message}`, "error");
  }
}

function createTripCell(text) {
  const cell = document.createElement("td");
  setText(cell, text);
  return cell;
}

function renderTrips(trips) {
  const rows = document.createDocumentFragment();
  if (!trips.length) {
    const row = document.createElement("tr");
    const cell = document.createElement("td");
    cell.colSpan = 5;
    cell.className = "empty-state";
    cell.textContent = "No active trips.";
    row.append(cell);
    rows.append(row);
  }

  for (const trip of trips) {
    const row = document.createElement("tr");
    if (trip.status === "ESCALATED") {
      row.classList.add("escalated");
    }

    const idCell = document.createElement("td");
    const selectTrip = document.createElement("button");
    selectTrip.type = "button";
    selectTrip.className = "trip-link";
    selectTrip.textContent = String(trip.tripId).slice(0, 8);
    selectTrip.setAttribute("aria-label", `Show timeline for trip ${trip.tripId}`);
    selectTrip.addEventListener("click", () => void loadTimeline(trip.tripId));
    idCell.append(selectTrip);
    row.append(idCell);

    const statusCell = document.createElement("td");
    const status = document.createElement("span");
    status.className = trip.status === "ESCALATED" ? "status-pill is-escalated" : "status-pill";
    status.textContent = trip.status;
    statusCell.append(status);
    row.append(statusCell);
    row.append(createTripCell(trip.severity));
    row.append(createTripCell(trip.triageSource));
    row.append(
      createTripCell(
        trip.assignedAmbulanceCallSign ||
          trip.assignedAmbulanceId ||
          "Not assigned",
      ),
    );
    rows.append(row);
  }
  ui.tripRows.replaceChildren(rows);
}

async function refreshTrips() {
  if (!dispatcherToken) {
    return;
  }
  try {
    const result = await request("/v1/trips", { token: dispatcherToken });
    renderTrips(result.data);
    updateCallerAmbulance(result.data);
  } catch (error) {
    setNotice(ui.dispatcherMessage, `Trip refresh failed: ${error.message}`, "error");
  }
}

function updateCallerAmbulance(trips) {
  if (!callerTripId) {
    return;
  }
  const trip = trips.find((item) => String(item.tripId) === String(callerTripId));
  if (!trip) {
    return;
  }
  if (trip.assignedAmbulanceCallSign) {
    setText(ui.callerAmbulance, `Assigned ambulance: ${trip.assignedAmbulanceCallSign}`);
  } else if (trip.assignedAmbulanceId) {
    setText(
      ui.callerAmbulance,
      `Assigned ambulance: ${String(trip.assignedAmbulanceId).slice(0, 8)}`,
    );
  }
}

async function refreshDispatcher() {
  await Promise.all([refreshFleet(), refreshTrips()]);
}

async function loadTimeline(tripId) {
  if (!dispatcherToken) {
    return;
  }
  setText(ui.timelineTripLabel, `Trip ${tripId}`);
  setText(ui.timelineList, "Loading timeline…");
  try {
    const result = await request(`/v1/trips/${encodeURIComponent(tripId)}/timeline`, {
      token: dispatcherToken,
    });
    const items = document.createDocumentFragment();
    if (!result.data.length) {
      const empty = document.createElement("li");
      empty.className = "empty-state";
      empty.textContent = "No timeline events yet.";
      items.append(empty);
    }
    for (const event of result.data) {
      const item = document.createElement("li");
      const title = document.createElement("span");
      title.className = "timeline-title";
      title.textContent = event.type;
      const time = document.createElement("time");
      time.dateTime = event.createdAt;
      time.textContent = new Date(event.createdAt).toLocaleString();
      const detail = document.createElement("pre");
      detail.textContent = JSON.stringify(event.detail, null, 2);
      item.append(title, time, detail);
      items.append(item);
    }
    ui.timelineList.replaceChildren(items);
  } catch (error) {
    setNotice(ui.dispatcherMessage, `Timeline request failed: ${error.message}`, "error");
  }
}

function updateCallerLocation(location) {
  const lat = Number(location.lat);
  const lon = Number(location.lon);
  if (!callerMap || !Number.isFinite(lat) || !Number.isFinite(lon)) {
    return;
  }
  const point = [lat, lon];
  const previousPoint = callerAmbulancePath[callerAmbulancePath.length - 1];
  if (!previousPoint || previousPoint[0] !== lat || previousPoint[1] !== lon) {
    callerAmbulancePath.push(point);
    if (callerPathPolyline) {
      callerPathPolyline.setLatLngs(callerAmbulancePath);
    }
  }
  if (!callerAmbulanceMarker) {
    callerAmbulanceMarker = L.circleMarker(point, {
      color: "#ffffff",
      fillColor: "#3479c7",
      fillOpacity: 1,
      radius: 9,
      weight: 3,
    }).addTo(callerMap);
  } else {
    callerAmbulanceMarker.setLatLng(point);
  }
  callerAmbulanceMarker.bindPopup(
    popupContent("Responding ambulance", String(location.ambulanceId || "")),
  );
  if (location.ambulanceId && ui.callerAmbulance.textContent === "Waiting for ambulance assignment.") {
    setText(
      ui.callerAmbulance,
      `Assigned ambulance: ${String(location.ambulanceId).slice(0, 8)}`,
    );
  }
  callerMap.panTo(point, { animate: true, duration: 0.35 });
}

function parseEtaSeconds(value) {
  if (value == null || value === "") {
    return null;
  }
  const seconds = Number(value);
  return Number.isFinite(seconds) ? seconds : null;
}

function renderCallerEta() {
  if (ARRIVED_TRIP_STATUSES.has(callerTripStatus)) {
    setText(ui.callerEta, "Arrived");
  } else if (ETA_TRIP_STATUSES.has(callerTripStatus) && callerEtaSeconds != null) {
    setText(ui.callerEta, `ETA ${Math.ceil(callerEtaSeconds / 60)} min`);
  } else if (ETA_TRIP_STATUSES.has(callerTripStatus)) {
    setText(ui.callerEta, "ETA pending");
  } else {
    setText(ui.callerEta, "ETA —");
  }
}

function renderCallerStatus(status) {
  callerTripStatus = String(status || "");
  setText(ui.callerStatus, callerTripStatus);
  renderCallerEta();

  if (TERMINAL_TRIP_STATUSES.has(callerTripStatus)) {
    callerReconnectPending = false;
    setNotice(ui.callerMessage, "Trip finished", "success");
    if (callerStream) {
      callerStream.close();
    }
    return;
  }

  if (callerReconnectPending) {
    callerReconnectPending = false;
    setNotice(
      ui.callerMessage,
      `Reconnected. Current state: ${callerTripStatus}.`,
      "success",
    );
  }
}

function listenForTrip(trip) {
  if (callerStream) {
    callerStream.close();
  }
  callerTripId = trip.tripId;
  callerTripStatus = String(trip.status || "");
  callerEtaSeconds = parseEtaSeconds(trip.etaSeconds);
  callerReconnectPending = false;
  callerAmbulancePath = [];
  if (callerPathPolyline) {
    callerPathPolyline.setLatLngs(callerAmbulancePath);
  }
  if (callerAmbulanceMarker) {
    callerAmbulanceMarker.remove();
    callerAmbulanceMarker = null;
  }
  setText(ui.callerAmbulance, "Waiting for ambulance assignment.");
  setText(
    ui.callerCapability,
    callerRequiredCapability
      ? `Required capability: ${callerRequiredCapability}`
      : "",
  );
  renderCallerStatus(callerTripStatus);
  if (TERMINAL_TRIP_STATUSES.has(callerTripStatus)) {
    return;
  }
  const streamUrl = new URL(`/v1/trips/${encodeURIComponent(trip.tripId)}/stream`, window.location.origin);
  streamUrl.searchParams.set("token", trip.trackingToken);
  callerStream = new EventSource(streamUrl);
  callerStream.addEventListener("status", (event) => {
    const update = JSON.parse(event.data);
    if (update.status) {
      const etaSeconds = parseEtaSeconds(update.etaSeconds);
      if (etaSeconds != null) {
        callerEtaSeconds = etaSeconds;
      }
      renderCallerStatus(update.status);
      void refreshTrips();
    }
  });
  callerStream.addEventListener("eta", (event) => {
    const update = JSON.parse(event.data);
    const etaSeconds = parseEtaSeconds(update.etaSeconds);
    if (etaSeconds != null) {
      callerEtaSeconds = etaSeconds;
      renderCallerEta();
    }
  });
  callerStream.addEventListener("location", (event) => {
    updateCallerLocation(JSON.parse(event.data));
  });
  callerStream.onerror = () => {
    if (TERMINAL_TRIP_STATUSES.has(callerTripStatus)) {
      setNotice(ui.callerMessage, "Trip finished", "success");
      return;
    }
    callerReconnectPending = true;
    setNotice(ui.callerMessage, "Reconnecting…", "info");
  };
}

document.getElementById("intake-form").addEventListener("submit", async (event) => {
  event.preventDefault();
  const form = event.currentTarget;
  const formData = new FormData(form);
  const requestBody = {
    lat: callerPickup.lat,
    lon: callerPickup.lon,
    patientCount: Number(formData.get("patientCount")),
    requiredCapability: formData.get("requiredCapability"),
    notes: formData.get("notes"),
  };
  const severity = formData.get("severity");
  if (severity) {
    requestBody.severity = severity;
  }

  setNotice(ui.callerMessage, "Submitting synthetic emergency…", "info");
  try {
    const result = await request("/v1/emergencies", {
      method: "POST",
      headers: { "Idempotency-Key": crypto.randomUUID() },
      body: requestBody,
    });
    const trip = result.data;
    callerRequiredCapability = requestBody.requiredCapability;
    setText(ui.callerTripId, `Trip ${trip.tripId}`);
    setText(
      ui.callerTriage,
      `Triage: ${trip.severity} · source: ${trip.triageSource}`,
    );
    setNotice(ui.callerMessage, "Emergency created. Live updates are connected below.", "success");
    listenForTrip(trip);
    void refreshTrips();
  } catch (error) {
    setNotice(ui.callerMessage, `Emergency request failed: ${error.message}`, "error");
  }
});

function renderOffer(offer) {
  activeOffer = offer;
  ui.offerCard.hidden = !offer;
  ui.driverNoOffer.hidden = Boolean(offer);
  if (!offer) {
    setText(ui.driverNoOffer, selectedAmbulanceId
      ? "No pending offer. Checking again automatically."
      : "Select an ambulance to check for offers.");
    return;
  }
  setText(ui.offerTripId, String(offer.tripId).slice(0, 8));
  setText(ui.offerPickup, `${offer.pickup.lat.toFixed(5)}, ${offer.pickup.lon.toFixed(5)}`);
  updateOfferCountdown();
}

function updateOfferCountdown() {
  if (!activeOffer) {
    return;
  }
  const remaining = Math.max(0, Math.ceil((Date.parse(activeOffer.expiresAt) - Date.now()) / 1000));
  setText(ui.offerCountdown, `${remaining}s`);
}

async function pollDriverOffer() {
  if (!driverToken || !selectedAmbulanceId) {
    return;
  }
  try {
    const result = await request("/v1/offers/mine", { token: driverToken });
    renderOffer(result.data);
  } catch (error) {
    setNotice(ui.driverMessage, `Offer check failed: ${error.message}`, "error");
  }
}

async function selectDriverAmbulance(ambulanceId) {
  selectedAmbulanceId = ambulanceId;
  driverToken = null;
  renderOffer(null);
  if (!ambulanceId) {
    return;
  }
  setNotice(ui.driverMessage, "Preparing driver access for this ambulance…", "info");
  try {
    driverToken = await requestDevToken("DRIVER", ambulanceId);
    setNotice(ui.driverMessage, "Driver access is ready for the selected ambulance.", "success");
    void pollDriverOffer();
  } catch (error) {
    setNotice(
      ui.driverMessage,
      `Driver token unavailable: ${error.message}. Start the API with the dev profile.`,
      "error",
    );
  }
}

ui.driverAmbulance.addEventListener("change", () => {
  void selectDriverAmbulance(ui.driverAmbulance.value);
});

document.getElementById("accept-offer").addEventListener("click", async () => {
  if (!activeOffer || !driverToken) {
    return;
  }
  const accepted = activeOffer;
  try {
    await request(`/v1/offers/${encodeURIComponent(accepted.offerId)}/accept`, {
      method: "POST",
      token: driverToken,
    });
    activeDriverTripId = accepted.tripId;
    setText(ui.driverActiveTrip, `Trip ${activeDriverTripId}`);
    for (const button of document.querySelectorAll("[data-driver-status]")) {
      button.disabled = false;
    }
    renderOffer(null);
    setNotice(ui.driverMessage, "Offer accepted. Update the trip status as the crew progresses.", "success");
    void pollDriverOffer();
  } catch (error) {
    setNotice(ui.driverMessage, `Offer could not be accepted: ${error.message}`, "error");
  }
});

document.getElementById("decline-offer").addEventListener("click", async () => {
  if (!activeOffer || !driverToken) {
    return;
  }
  const declined = activeOffer;
  try {
    await request(`/v1/offers/${encodeURIComponent(declined.offerId)}/decline`, {
      method: "POST",
      token: driverToken,
    });
    renderOffer(null);
    setNotice(ui.driverMessage, "Offer declined.", "success");
    void refreshDispatcher();
  } catch (error) {
    setNotice(ui.driverMessage, `Offer could not be declined: ${error.message}`, "error");
  }
});

for (const button of document.querySelectorAll("[data-driver-status]")) {
  button.addEventListener("click", async () => {
    if (!activeDriverTripId || !driverToken) {
      return;
    }
    const status = button.dataset.driverStatus;
    try {
      await request(`/v1/trips/${encodeURIComponent(activeDriverTripId)}/status`, {
        method: "POST",
        token: driverToken,
        body: { status },
      });
      setText(ui.driverActiveTrip, `Trip ${activeDriverTripId} · ${status}`);
      setNotice(ui.driverMessage, `Trip status updated to ${status}.`, "success");
      if (status === "COMPLETED") {
        activeDriverTripId = null;
        for (const statusButton of document.querySelectorAll("[data-driver-status]")) {
          statusButton.disabled = true;
        }
      }
      void refreshTrips();
    } catch (error) {
      setNotice(ui.driverMessage, `Status update failed: ${error.message}`, "error");
    }
  });
}

for (const button of document.querySelectorAll("[data-tab]")) {
  button.addEventListener("click", () => {
    const selectedTab = button.dataset.tab;
    for (const tabButton of document.querySelectorAll("[data-tab]")) {
      const active = tabButton === button;
      tabButton.classList.toggle("is-active", active);
      tabButton.setAttribute("aria-selected", String(active));
    }
    for (const panel of document.querySelectorAll(".tab-panel")) {
      panel.hidden = panel.id !== `${selectedTab}-panel`;
    }
    if (selectedTab === "dispatcher" && fleetMap) {
      fleetMap.invalidateSize();
      void refreshDispatcher();
    } else if (selectedTab === "caller" && callerMap) {
      callerMap.invalidateSize();
    }
  });
}

async function initializeDemo() {
  initializeMaps();
  const tokenResults = await Promise.allSettled([
    requestDevToken("DISPATCHER"),
    requestDevToken("DRIVER", DRIVER_TOKEN_PLACEHOLDER),
  ]);
  const authProblems = [];
  if (tokenResults[0].status === "fulfilled") {
    dispatcherToken = tokenResults[0].value;
  } else {
    authProblems.push(`Dispatcher token: ${tokenResults[0].reason.message}`);
  }
  if (tokenResults[1].status === "rejected") {
    authProblems.push(`Driver token: ${tokenResults[1].reason.message}`);
  }

  if (authProblems.length) {
    setNotice(
      ui.authMessage,
      `${authProblems.join(" ")} Development tokens require the API's dev profile; caller intake remains unauthenticated.`,
      "error",
    );
  } else {
    setNotice(ui.authMessage, "Local dev tokens acquired. This demo is for synthetic data only.", "info");
  }

  if (dispatcherToken) {
    await refreshDispatcher();
  }
  window.setInterval(refreshDispatcher, 2000);
  window.setInterval(pollDriverOffer, 1000);
  window.setInterval(updateOfferCountdown, 250);
}

void initializeDemo();
