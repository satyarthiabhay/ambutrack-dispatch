(() => {
  "use strict";

  const CENTER = [12.9716, 77.5946];
  const BOUNDS = "77.53,12.92,77.64,13.03";
  const byId = (id) => document.getElementById(id);
  const state = {
    role: "CALLER",
    mode: "LOGIN",
    auth: null,
    pickup: null,
    lastRequest: null,
    trip: null,
    tripStatus: null,
    eventSource: null,
    reconnecting: false,
    callerMap: null,
    dispatcherMap: null,
    driverMap: null,
    fleetLayers: new Map(),
    pickupMarker: null,
    ambulanceMarker: null,
    callerPath: null,
    callerPathPoints: [],
    driverMarker: null,
    driverPath: null,
    driverPosition: { lat: CENTER[0], lon: CENTER[1] },
    offer: null,
    activeTrip: null,
    driverStatus: null,
    offline: false,
    pollHandle: null,
    countdownHandle: null,
    fleetHandle: null,
    tripHandle: null,
    selectedTripId: null
  };

  function setText(id, value) {
    byId(id).textContent = value == null || value === "" ? "—" : String(value);
  }

  function setError(id, value) {
    byId(id).textContent = value == null ? "" : String(value);
  }

  function make(tag, textValue, className) {
    const node = document.createElement(tag);
    if (textValue != null) node.textContent = String(textValue);
    if (className) node.className = className;
    return node;
  }

  async function request(path, options = {}) {
    const headers = new Headers(options.headers || {});
    if (options.body !== undefined) headers.set("Content-Type", "application/json");
    if (options.token) headers.set("Authorization", `Bearer ${options.token}`);
    const response = await fetch(path, {
      method: options.method || "GET",
      headers,
      body: options.body === undefined ? undefined : JSON.stringify(options.body)
    });
    const raw = await response.text();
    let data = null;
    if (raw) {
      try {
        data = JSON.parse(raw);
      } catch {
        data = raw;
      }
    }
    if (!response.ok) {
      const message = data && typeof data === "object"
        ? (data.detail || data.message || data.error || response.statusText)
        : (data || response.statusText);
      throw new Error(`${response.status}: ${message}`);
    }
    return data;
  }

  function closeTimers() {
    ["pollHandle", "countdownHandle", "fleetHandle", "tripHandle"].forEach((key) => {
      if (state[key] !== null) clearInterval(state[key]);
      state[key] = null;
    });
    if (state.eventSource) state.eventSource.close();
    state.eventSource = null;
  }

  function setView(view) {
    ["auth-view", "caller-view", "dispatcher-view", "driver-view"].forEach((id) => {
      byId(id).classList.toggle("hidden", id !== view);
    });
    byId("logout").classList.toggle("hidden", view === "auth-view");
    window.setTimeout(() => {
      [state.callerMap, state.dispatcherMap, state.driverMap].forEach((map) => {
        if (map) map.invalidateSize();
      });
    }, 50);
  }

  function setMode(mode) {
    state.mode = mode;
    byId("login-mode").classList.toggle("selected", mode === "LOGIN");
    byId("register-mode").classList.toggle("selected", mode === "REGISTER");
    byId("auth-submit").textContent = mode === "LOGIN" ? "Login" : "Create account";
    byId("driver-fields").classList.toggle("hidden", mode !== "REGISTER" || state.role !== "DRIVER");
    byId("password").autocomplete = mode === "LOGIN" ? "current-password" : "new-password";
  }

  function chooseRole(role) {
    state.role = role;
    document.querySelectorAll(".role-button").forEach((button) => {
      button.classList.toggle("selected", button.dataset.role === role);
    });
    byId("driver-fields").classList.toggle("hidden", state.mode !== "REGISTER" || role !== "DRIVER");
    setError("auth-error", "");
  }

  function demoCredentials() {
    byId("username").value = `demo-${state.role.toLowerCase()}`;
    byId("password").value = "demo123";
    if (state.mode === "REGISTER" && state.role === "DRIVER") {
      byId("call-sign").value = `LOCAL-${Math.random().toString(36).slice(2, 7).toUpperCase()}`;
      byId("capability").value = "ALS";
    }
  }

  function fillAuthSample() {
    if (state.mode === "LOGIN") {
      demoCredentials();
      return;
    }
    byId("username").value = `sample-${state.role.toLowerCase()}`;
    byId("password").value = "sample123";
    if (state.role === "DRIVER") {
      byId("call-sign").value = "SAMPLE-DRIVER";
      byId("capability").value = "BLS";
    }
  }

  async function authenticate(event) {
    event.preventDefault();
    setError("auth-error", "");
    const body = {
      username: byId("username").value.trim(),
      password: byId("password").value,
      role: state.role
    };
    if (state.mode === "REGISTER" && state.role === "DRIVER") {
      body.callSign = byId("call-sign").value.trim();
      body.capability = byId("capability").value;
    }
    try {
      state.auth = await request(
        state.mode === "LOGIN" ? "/v1/auth/login" : "/v1/auth/register",
        { method: "POST", body }
      );
      if (state.auth.role !== state.role) throw new Error("The selected role does not match this account.");
      byId("local-message").textContent = "Local profile connected.";
      enterRoleView();
    } catch (error) {
      setError("auth-error", error.message);
    }
  }

  function initMap(id) {
    if (!window.L) {
      const map = byId(id);
      map.textContent = "The map library could not be loaded. Check your internet connection and reload.";
      return null;
    }
    const map = L.map(id).setView(CENTER, 13);
    L.tileLayer("https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png", {
      maxZoom: 19,
      attribution: "&copy; OpenStreetMap contributors"
    }).addTo(map);
    return map;
  }

  function markerIcon(kind) {
    return L.divIcon({
      className: "",
      html: `<span class="${kind}-dot"></span>`,
      iconSize: [16, 16],
      iconAnchor: [8, 8]
    });
  }

  function mapLayerGroup(map) {
    return L.layerGroup().addTo(map);
  }

  function initCallerMap() {
    if (state.callerMap || !window.L) return;
    state.callerMap = initMap("caller-map");
    if (!state.callerMap) return;
    state.callerPath = L.polyline([], { color: "#15a98b", weight: 4 }).addTo(state.callerMap);
    state.callerMap.on("click", (event) => {
      state.pickup = { lat: event.latlng.lat, lon: event.latlng.lng };
      if (state.pickupMarker) state.callerMap.removeLayer(state.pickupMarker);
      state.pickupMarker = L.marker(event.latlng, { icon: markerIcon("pickup") }).addTo(state.callerMap);
      setText("pickup-label", `${state.pickup.lat.toFixed(5)}, ${state.pickup.lon.toFixed(5)}`);
    });
  }

  function initDispatcherMap() {
    if (state.dispatcherMap || !window.L) return;
    state.dispatcherMap = initMap("dispatcher-map");
    if (state.dispatcherMap) state.dispatcherLayer = mapLayerGroup(state.dispatcherMap);
  }

  function initDriverMap() {
    if (state.driverMap || !window.L) return;
    state.driverMap = initMap("driver-map");
    if (!state.driverMap) return;
    state.driverPath = L.polyline([], { color: "#15a98b", weight: 4 }).addTo(state.driverMap);
    state.driverMarker = L.marker(CENTER, { icon: markerIcon("ambulance") }).addTo(state.driverMap);
    renderDriverPosition();
  }

  function renderDriverPosition() {
    if (!state.driverMarker) return;
    state.driverMarker.setLatLng([state.driverPosition.lat, state.driverPosition.lon]);
    setText(
      "driver-location",
      `${state.driverPosition.lat.toFixed(5)}, ${state.driverPosition.lon.toFixed(5)}`
    );
  }

  function enterRoleView() {
    closeTimers();
    if (!state.auth) return;
    if (state.role === "CALLER") {
      setText("caller-user", state.auth.username);
      setView("caller-view");
      initCallerMap();
    } else if (state.role === "DISPATCHER") {
      setText("dispatcher-user", state.auth.username);
      setView("dispatcher-view");
      initDispatcherMap();
      refreshDispatcher();
      state.fleetHandle = window.setInterval(refreshFleet, 2000);
      state.tripHandle = window.setInterval(refreshTrips, 2000);
    } else {
      setText("driver-user", state.auth.username);
      const ambulance = [state.auth.callSign, state.auth.capability].filter(Boolean).join(" · ");
      setText("driver-ambulance", ambulance || state.auth.ambulanceId);
      setView("driver-view");
      initDriverMap();
      state.offer = null;
      state.activeTrip = null;
      state.driverStatus = null;
      state.offline = false;
      setDriverMessage("Online. Waiting for an offer.");
      pollOffer();
      state.pollHandle = window.setInterval(pollOffer, 1000);
      state.countdownHandle = window.setInterval(updateCountdown, 250);
    }
  }

  function logout() {
    closeTimers();
    state.auth = null;
    state.trip = null;
    state.lastRequest = null;
    setView("auth-view");
    setText("local-message", "Signed out. Sign in or create a local demo account.");
  }

  function showCallerSample() {
    byId("severity").value = "CRITICAL";
    byId("patient-count").value = "1";
    byId("required-capability").value = "ALS";
    byId("notes").value = "Vehicle collision; caller is conscious and needs assistance.";
    if (!state.pickup && state.callerMap) {
      state.pickup = { lat: CENTER[0] + 0.001, lon: CENTER[1] + 0.001 };
      if (state.pickupMarker) state.callerMap.removeLayer(state.pickupMarker);
      state.pickupMarker = L.marker(
        [state.pickup.lat, state.pickup.lon],
        { icon: markerIcon("pickup") }
      ).addTo(state.callerMap);
      setText("pickup-label", `${state.pickup.lat.toFixed(5)}, ${state.pickup.lon.toFixed(5)}`);
    }
  }

  function emergencyBody() {
    if (!state.pickup) throw new Error("Choose a pickup location on the map first.");
    return {
      lat: state.pickup.lat,
      lon: state.pickup.lon,
      severity: byId("severity").value,
      patientCount: Number(byId("patient-count").value),
      requiredCapability: byId("required-capability").value,
      notes: byId("notes").value
    };
  }

  async function submitEmergency(event) {
    event.preventDefault();
    setError("caller-error", "");
    try {
      state.lastRequest = {
        body: emergencyBody(),
        key: crypto.randomUUID()
      };
      await createEmergency(state.lastRequest);
    } catch (error) {
      setError("caller-error", error.message);
    }
  }

  async function createEmergency(savedRequest) {
    const result = await request("/v1/emergencies", {
      method: "POST",
      token: state.auth.accessToken,
      headers: { "Idempotency-Key": savedRequest.key },
      body: savedRequest.body
    });
    state.trip = result;
    state.tripStatus = result.status;
    state.callerPathPoints = [];
    byId("tracking-card").classList.remove("hidden");
    byId("retry-request").classList.remove("hidden");
    setText("triage-badge", result.triageSource || "RULES");
    setText("triage-severity", result.severity || "");
    renderTripState(result.status, null);
    connectTripStream(result.tripId, result.trackingToken);
  }

  async function retryEmergency() {
    if (!state.lastRequest) return;
    setError("caller-error", "");
    try {
      await createEmergency(state.lastRequest);
    } catch (error) {
      setError("caller-error", error.message);
    }
  }

  function connectTripStream(tripId, trackingToken) {
    if (state.eventSource) state.eventSource.close();
    const url = `/v1/trips/${encodeURIComponent(tripId)}/stream?token=${encodeURIComponent(trackingToken)}`;
    const source = new EventSource(url);
    state.eventSource = source;
    source.onopen = () => {
      if (isTerminal(state.tripStatus)) {
        setText("sse-state", "Trip finished");
        source.close();
      } else if (state.reconnecting) {
        setText("sse-state", "Reconnected; refreshing current state…");
      } else {
        setText("sse-state", "Live tracking connected");
      }
    };
    source.addEventListener("status", (event) => {
      const data = JSON.parse(event.data);
      state.tripStatus = data.status;
      if (data.callSign) setText("trip-call-sign", data.callSign);
      renderTripState(data.status, null);
      if (state.reconnecting && !isTerminal(data.status)) {
        setText("sse-state", "Live tracking reconnected; current state restored");
        state.reconnecting = false;
      }
      if (isTerminal(data.status)) {
        setText("sse-state", "Trip finished");
        source.close();
      }
    });
    source.addEventListener("location", (event) => {
      const data = JSON.parse(event.data);
      if (data.callSign) setText("trip-call-sign", data.callSign);
      renderCallerLocation(data);
    });
    source.addEventListener("eta", (event) => {
      const data = JSON.parse(event.data);
      renderTripState(state.tripStatus, data);
    });
    source.onerror = () => {
      if (isTerminal(state.tripStatus)) {
        setText("sse-state", "Trip finished");
        source.close();
      } else {
        state.reconnecting = true;
        setText("sse-state", "Reconnecting…");
      }
    };
  }

  function isTerminal(status) {
    return status === "COMPLETED" || status === "CANCELLED";
  }

  function renderTripState(status, eta) {
    if (status) setText("trip-status", status.replaceAll("_", " "));
    if (status === "ON_SCENE" || status === "AT_HOSPITAL") {
      setText("trip-eta", "Arrived");
    } else if (eta && (status === "EN_ROUTE_TO_PATIENT" || status === "TRANSPORTING")) {
      const seconds = eta.etaSeconds ?? eta.eta_seconds ?? eta.seconds;
      setText("trip-eta", seconds == null ? "En route" : `${Math.max(1, Math.ceil(Number(seconds) / 60))} min`);
    } else if (status !== "EN_ROUTE_TO_PATIENT" && status !== "TRANSPORTING") {
      setText("trip-eta", "—");
    }
  }

  function renderCallerLocation(data) {
    if (!state.callerMap || data.lat == null || data.lon == null) return;
    const point = [Number(data.lat), Number(data.lon)];
    state.callerPathPoints.push(point);
    if (state.ambulanceMarker) {
      state.ambulanceMarker.setLatLng(point);
    } else {
      state.ambulanceMarker = L.marker(point, { icon: markerIcon("ambulance") }).addTo(state.callerMap);
    }
    state.callerPath.setLatLngs(state.callerPathPoints);
  }

  async function refreshDispatcher() {
    await Promise.all([refreshFleet(), refreshTrips()]);
  }

  async function refreshFleet() {
    if (!state.auth || !state.dispatcherMap) return;
    try {
      const fleet = await request(`/v1/fleet?bbox=${encodeURIComponent(BOUNDS)}`, {
        token: state.auth.accessToken
      });
      const activeIds = new Set();
      fleet.forEach((unit) => {
        activeIds.add(unit.ambulanceId);
        const color = unit.status === "STALE" ? "#ff6470"
          : (unit.status === "AVAILABLE" ? "#48c79f" : "#ff9a67");
        const position = [unit.lat, unit.lon];
        let marker = state.fleetLayers.get(unit.ambulanceId);
        if (!marker) {
          marker = L.circleMarker(position, { radius: 7, color: "#f0f7ec", weight: 2, fillColor: color, fillOpacity: 1 });
          const label = document.createElement("span");
          label.textContent = `${unit.status} · ${unit.ambulanceId}`;
          marker.bindTooltip(label);
          marker.addTo(state.dispatcherMap);
          state.fleetLayers.set(unit.ambulanceId, marker);
        } else {
          marker.setLatLng(position);
          marker.setStyle({ fillColor: color });
        }
      });
      state.fleetLayers.forEach((marker, id) => {
        if (!activeIds.has(id)) {
          state.dispatcherMap.removeLayer(marker);
          state.fleetLayers.delete(id);
        }
      });
    } catch (error) {
      setError("dispatcher-error", error.message);
    }
  }

  async function refreshTrips() {
    if (!state.auth) return;
    try {
      const trips = await request("/v1/trips", { token: state.auth.accessToken });
      const tbody = byId("trip-rows");
      tbody.replaceChildren();
      trips.forEach((trip) => {
        const row = make("tr", null, trip.status === "ESCALATED" ? "escalated" : "");
        const idCell = make("td");
        const select = make("button", trip.tripId);
        select.type = "button";
        select.addEventListener("click", () => selectTrip(trip));
        idCell.append(select);
        row.append(
          idCell,
          make("td", trip.status),
          make("td", trip.severity),
          make("td", trip.triageSource),
          make("td", trip.assignedAmbulanceCallSign || "—")
        );
        tbody.append(row);
      });
    } catch (error) {
      setError("dispatcher-error", error.message);
    }
  }

  async function selectTrip(trip) {
    state.selectedTripId = trip.tripId;
    setError("dispatcher-error", "");
    const detail = byId("trip-details");
    detail.replaceChildren();
    detail.append(make("h3", `Timeline · ${trip.tripId}`));
    try {
      const timeline = await request(`/v1/trips/${encodeURIComponent(trip.tripId)}/timeline`, {
        token: state.auth.accessToken
      });
      timeline.forEach((item) => {
        const entry = make("div", null, "timeline-item");
        entry.append(
          make("strong", `${item.type} · ${item.createdAt}`),
          make("div", JSON.stringify(item.detail))
        );
        detail.append(entry);
      });
      const actions = make("div", null, "button-row");
      const replay = make("button", "Replay track");
      replay.type = "button";
      replay.className = "secondary";
      replay.addEventListener("click", () => replayTrack(trip.tripId));
      actions.append(replay);
      detail.append(actions);
      byId("cancel-form").classList.toggle(
        "hidden",
        ["COMPLETED", "CANCELLED"].includes(trip.status)
      );
    } catch (error) {
      setError("dispatcher-error", error.message);
    }
  }

  async function replayTrack(tripId) {
    try {
      const points = await request(`/v1/trips/${encodeURIComponent(tripId)}/track`, {
        token: state.auth.accessToken
      });
      const path = points.filter((point) => !point.anomalous)
        .map((point) => [point.lat, point.lon]);
      if (!path.length || !state.dispatcherMap) return;
      const line = L.polyline([], { color: "#c5f06b", weight: 4 }).addTo(state.dispatcherMap);
      let index = 0;
      const play = window.setInterval(() => {
        line.addLatLng(path[index]);
        state.dispatcherMap.panTo(path[index]);
        index += 1;
        if (index >= path.length) clearInterval(play);
      }, 350);
    } catch (error) {
      setError("dispatcher-error", error.message);
    }
  }

  async function cancelSelectedTrip(event) {
    event.preventDefault();
    if (!state.selectedTripId) return;
    try {
      await request(`/v1/trips/${encodeURIComponent(state.selectedTripId)}/cancel`, {
        method: "POST",
        token: state.auth.accessToken,
        body: { reason: byId("cancel-reason").value.trim() }
      });
      setText("dispatcher-error", "Trip cancelled.");
      byId("cancel-form").classList.add("hidden");
      await refreshTrips();
    } catch (error) {
      setError("dispatcher-error", error.message);
    }
  }

  async function resetDemo() {
    if (!window.confirm("Reset trips and fleet locations for this local demo?")) return;
    try {
      await request("/v1/demo/reset", {
        method: "POST",
        token: state.auth.accessToken
      });
      setText("dispatcher-error", "Demo state reset.");
      await refreshDispatcher();
    } catch (error) {
      setError("dispatcher-error", error.message);
    }
  }

  async function pollOffer() {
    if (!state.auth || state.role !== "DRIVER") return;
    try {
      const offer = await request("/v1/offers/mine", { token: state.auth.accessToken });
      if (offer) {
        state.offer = offer;
        setText("offer-state", "New offer");
        setText("offer-trip", `Trip ${offer.tripId}`);
        setText("offer-pickup", `Pickup ${Number(offer.pickup.lat).toFixed(5)}, ${Number(offer.pickup.lon).toFixed(5)}`);
        byId("accept-offer").disabled = false;
        byId("decline-offer").disabled = false;
        byId("drive-to-pickup").disabled = true;
      } else if (!state.activeTrip) {
        state.offer = null;
        setText("offer-state", "No pending offer");
        setText("offer-trip", "");
        setText("offer-pickup", "");
        setText("offer-countdown", "");
        byId("accept-offer").disabled = true;
        byId("decline-offer").disabled = true;
      }
      updateCountdown();
    } catch (error) {
      setError("driver-error", error.message);
    }
  }

  function updateCountdown() {
    if (!state.offer) return;
    const seconds = Math.max(0, Math.ceil((Date.parse(state.offer.expiresAt) - Date.now()) / 1000));
    setText("offer-countdown", `${seconds}s remaining`);
  }

  async function acceptOffer() {
    if (!state.offer) return;
    try {
      await request(`/v1/offers/${encodeURIComponent(state.offer.offerId)}/accept`, {
        method: "POST",
        token: state.auth.accessToken
      });
      state.activeTrip = {
        tripId: state.offer.tripId,
        pickup: state.offer.pickup
      };
      state.offer = null;
      state.driverStatus = "ASSIGNED";
      byId("offer-state").textContent = "Offer accepted";
      byId("offer-countdown").textContent = "";
      byId("accept-offer").disabled = true;
      byId("decline-offer").disabled = true;
      byId("drive-to-pickup").disabled = state.offline;
      byId("driver-status-panel").classList.remove("hidden");
      renderDriverStatus();
    } catch (error) {
      setError("driver-error", error.message);
    }
  }

  async function declineOffer() {
    if (!state.offer) return;
    try {
      await request(`/v1/offers/${encodeURIComponent(state.offer.offerId)}/decline`, {
        method: "POST",
        token: state.auth.accessToken
      });
      state.offer = null;
      setText("offer-state", "Offer declined. Checking for the next offer…");
      byId("accept-offer").disabled = true;
      byId("decline-offer").disabled = true;
      await pollOffer();
    } catch (error) {
      setError("driver-error", error.message);
    }
  }

  function renderDriverStatus() {
    setText("driver-trip-status", state.driverStatus || "—");
    const next = {
      ASSIGNED: "EN_ROUTE_TO_PATIENT",
      EN_ROUTE_TO_PATIENT: "ON_SCENE",
      ON_SCENE: "TRANSPORTING",
      TRANSPORTING: "AT_HOSPITAL",
      AT_HOSPITAL: "COMPLETED"
    }[state.driverStatus];
    const buttons = byId("status-buttons");
    buttons.replaceChildren();
    if (!next) return;
    const button = make("button", `Mark ${next.replaceAll("_", " ")}`);
    button.type = "button";
    button.disabled = state.offline;
    button.addEventListener("click", () => changeDriverStatus(next));
    buttons.append(button);
  }

  async function changeDriverStatus(status) {
    if (!state.activeTrip) return;
    try {
      await request(`/v1/trips/${encodeURIComponent(state.activeTrip.tripId)}/status`, {
        method: "POST",
        token: state.auth.accessToken,
        body: { status }
      });
      state.driverStatus = status;
      renderDriverStatus();
    } catch (error) {
      setError("driver-error", error.message);
    }
  }

  function haversineKm(from, to) {
    const radians = (degrees) => degrees * Math.PI / 180;
    const dLat = radians(to.lat - from.lat);
    const dLon = radians(to.lon - from.lon);
    const a = Math.sin(dLat / 2) ** 2
      + Math.cos(radians(from.lat)) * Math.cos(radians(to.lat)) * Math.sin(dLon / 2) ** 2;
    return 6371 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
  }

  function delay(milliseconds) {
    return new Promise((resolve) => window.setTimeout(resolve, milliseconds));
  }

  async function sendDriverPing(position) {
    await request(`/v1/ambulances/${encodeURIComponent(state.auth.ambulanceId)}/pings`, {
      method: "POST",
      token: state.auth.accessToken,
      body: [{
        lat: position.lat,
        lon: position.lon,
        speedKmh: 40,
        heading: 90,
        timestamp: new Date().toISOString()
      }]
    });
  }

  async function driveToPickup() {
    if (!state.activeTrip || state.offline) return;
    byId("drive-to-pickup").disabled = true;
    setError("driver-error", "");
    try {
      if (state.driverStatus === "ASSIGNED") {
        await changeDriverStatus("EN_ROUTE_TO_PATIENT");
      }
      const destination = {
        lat: Number(state.activeTrip.pickup.lat),
        lon: Number(state.activeTrip.pickup.lon)
      };
      const distance = haversineKm(state.driverPosition, destination);
      const steps = Math.max(1, Math.ceil(distance * 1000 / 60));
      state.driverPath.setLatLngs([[state.driverPosition.lat, state.driverPosition.lon]]);
      for (let step = 1; step <= steps; step += 1) {
        const fraction = step / steps;
        const position = {
          lat: state.driverPosition.lat + (destination.lat - state.driverPosition.lat) * fraction,
          lon: state.driverPosition.lon + (destination.lon - state.driverPosition.lon) * fraction
        };
        await delay(1000);
        await sendDriverPing(position);
        state.driverPosition = position;
        state.driverPath.addLatLng([position.lat, position.lon]);
        renderDriverPosition();
      }
      if (state.driverStatus === "EN_ROUTE_TO_PATIENT") {
        await changeDriverStatus("ON_SCENE");
      }
      setDriverMessage("Arrived at pickup.");
    } catch (error) {
      setError("driver-error", error.message);
    } finally {
      byId("drive-to-pickup").disabled = state.offline || !state.activeTrip;
    }
  }

  async function goOffline() {
    try {
      await request("/v1/demo/offline", {
        method: "POST",
        token: state.auth.accessToken
      });
      state.offline = true;
      byId("go-offline").disabled = true;
      byId("drive-to-pickup").disabled = true;
      renderDriverStatus();
      setDriverMessage("Offline. Stale detection will mark this ambulance after 30 seconds.");
    } catch (error) {
      setError("driver-error", error.message);
    }
  }

  async function sendGpsJump() {
    const jump = {
      lat: state.driverPosition.lat + 0.5,
      lon: state.driverPosition.lon + 0.5
    };
    try {
      await request(`/v1/ambulances/${encodeURIComponent(state.auth.ambulanceId)}/pings`, {
        method: "POST",
        token: state.auth.accessToken,
        body: [{
          lat: jump.lat,
          lon: jump.lon,
          speedKmh: 80,
          heading: 90,
          timestamp: new Date().toISOString()
        }]
      });
      setDriverMessage("GPS jump submitted as anomalous; the valid location marker should not jump.");
    } catch (error) {
      setError("driver-error", error.message);
    }
  }

  function setDriverMessage(message) {
    setText("driver-message", message);
  }

  document.querySelectorAll(".role-button").forEach((button) => {
    button.addEventListener("click", () => chooseRole(button.dataset.role));
  });
  byId("login-mode").addEventListener("click", () => setMode("LOGIN"));
  byId("register-mode").addEventListener("click", () => setMode("REGISTER"));
  byId("auth-form").addEventListener("submit", authenticate);
  byId("auth-sample").addEventListener("click", fillAuthSample);
  byId("demo-account").addEventListener("click", () => {
    setMode("LOGIN");
    demoCredentials();
    byId("auth-form").requestSubmit();
  });
  byId("logout").addEventListener("click", logout);
  byId("emergency-form").addEventListener("submit", submitEmergency);
  byId("emergency-sample").addEventListener("click", showCallerSample);
  byId("retry-request").addEventListener("click", retryEmergency);
  byId("cancel-form").addEventListener("submit", cancelSelectedTrip);
  byId("cancel-sample").addEventListener("click", () => {
    byId("cancel-reason").value = "Duplicate request; no longer needed.";
  });
  byId("reset-demo").addEventListener("click", resetDemo);
  byId("accept-offer").addEventListener("click", acceptOffer);
  byId("decline-offer").addEventListener("click", declineOffer);
  byId("drive-to-pickup").addEventListener("click", driveToPickup);
  byId("go-offline").addEventListener("click", goOffline);
  byId("gps-jump").addEventListener("click", sendGpsJump);

  setMode("LOGIN");
  setView("auth-view");
  request("/actuator/health").then(() => {
    byId("local-message").textContent = "Local API is ready. Sign in or create a local demo account.";
  }).catch((error) => {
    byId("local-message").textContent = `Local API is unavailable: ${error.message}`;
  });
})();
