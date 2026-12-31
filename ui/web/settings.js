<script>
const $ = (id) => document.getElementById(id);
const api = () => window.pywebview.api;
const KEY_SITE = "https://aistudio.google.com";
let D = null;            // settings from Python
let detectedModels = [];
let detectTimer = null;

window.settings = {
  async open(reason) {
    try {
      D = await api().get_settings();
      $("err").textContent = $("wErr").textContent = "";
      fill();
      const missing = !!reason && reason.startsWith("missing_key:");
      if (missing) setup(1); else endSetup();
      showUpdate(await api().update_info());
      if (D.key_hint) refreshModels("");
      loadSkills();
    } finally {
      api().reveal();   // shown only once filled in
    }
  },
  progress: (state, text) => tryProgress(state, text),
};

// ---------- tabs ----------
function tab(name) {
  document.querySelectorAll("#nav button").forEach((b) => b.classList.toggle("on", b.dataset.tab === name));
  document.querySelectorAll("#content section").forEach((s) => (s.hidden = s.dataset.tab !== name));
}
document.querySelectorAll("#nav button").forEach((b) => (b.onclick = () => tab(b.dataset.tab)));

// ---------- fill the form ----------
function seg(id, value) {
  document.querySelectorAll(`#${id} button`).forEach((b) => b.classList.toggle("on", b.dataset.v === value));
}
function segValue(id) { const on = document.querySelector(`#${id} button.on`); return on ? on.dataset.v : null; }
["confirmSeg", "captureSeg", "speakSeg", "fallbackSeg", "gridSeg"].forEach((id) =>
  document.querySelectorAll(`#${id} button`).forEach((b) => (b.onclick = () => seg(id, b.dataset.v))));

function fill() {
  seg("confirmSeg", D.confirm);
  seg("captureSeg", D.hide_from_capture === false ? "show" : "hide");
  seg("speakSeg", D.speak_replies === false ? "off" : "on");
  seg("fallbackSeg", D.auto_fallback === false ? "off" : "on");
  seg("gridSeg", D.visual_grid === false ? "off" : "on");
  $("wAllow").checked = D.confirm === "never";
  $("talkSel").value = D.talk === "hands_free" ? "hands_free:" : "hold:" + (D.hold_keys || "ctrl+alt");
  const mic = $("micSel");
  mic.replaceChildren(new Option("Windows default", ""));
  const mics = [...(D.mics || [])];
  if (D.input_device && !mics.includes(D.input_device)) mics.push(D.input_device);   // unplugged right now
  mics.forEach((n) => mic.add(new Option(n, n)));
  mic.value = D.input_device || "";
  const voice = $("voiceSel");
  voice.replaceChildren();
  (D.voices || []).forEach((v) => voice.add(new Option(`${v.name} — ${v.desc}`, v.name)));
  voice.value = D.voice_name || "Aoede";
  $("modelInput").value = D.live_model || "gemini-live-2.5-flash-preview";
  $("modelFilter").value = "";
  $("key").value = "";
  $("key").placeholder = D.key_hint ? "Paste a new key to replace it" : "Paste key";
  $("keyStatus").textContent = D.key_hint ? "Saved " + D.key_hint : "Not set";
  $("keyStatus").classList.toggle("set", !!D.key_hint);
  renderModels();
}
["keyLink", "wLink"].forEach((id) => ($(id).onclick = (e) => { e.preventDefault(); api().open_url(KEY_SITE); }));

// ---------- Live Skills ----------
function renderSkills(skills) {
  const box = $("skillList");
  box.replaceChildren();
  (skills || []).forEach((s) => {
    const card = document.createElement("div");
    card.className = "skillcard";
    const top = document.createElement("div");
    top.className = "skilltop";
    const title = document.createElement("span");
    title.className = "skilltitle";
    title.textContent = s.name;
    const badge = document.createElement("span");
    badge.className = "skillbadge" + (s.builtin ? "" : " custom");
    badge.textContent = s.builtin ? "World Skill" : "Learned";
    top.append(title, badge);
    if (!s.builtin) {
      const del = document.createElement("button");
      del.type = "button";
      del.className = "skilldel";
      del.textContent = "Remove";
      del.onclick = async () => {
        const res = await api().delete_skill(s.name);
        if (res && res.skills) renderSkills(res.skills);
      };
      top.appendChild(del);
    }
    const desc = document.createElement("div");
    desc.className = "skilldesc";
    desc.textContent = s.instructions + (s.apps ? ` (Apps: ${s.apps})` : "");
    card.append(top, desc);
    box.appendChild(card);
  });
}

async function loadSkills() {
  try {
    renderSkills(await api().get_skills());
  } catch (e) {}
}

$("addSkillBtn").onclick = async () => {
  $("skillErr").textContent = "";
  const res = await api().add_skill({
    name: $("skillName").value.trim(),
    apps: $("skillApps").value.trim(),
    instructions: $("skillInst").value.trim(),
  });
  if (res && res.error) { $("skillErr").textContent = res.error; return; }
  $("skillName").value = $("skillApps").value = $("skillInst").value = "";
  if (res && res.skills) renderSkills(res.skills);
};

// ---------- auto-detected Gemini Live models ----------
function renderModels() {
  const box = $("modelList");
  const q = ($("modelFilter").value || "").trim().toLowerCase();
  const cur = ($("modelInput").value || "").trim();
  const items = detectedModels.filter((m) =>
    !q || m.id.toLowerCase().includes(q) || (m.display_name || "").toLowerCase().includes(q));
  box.replaceChildren();
  if (!items.length) {
    const empty = document.createElement("div");
    empty.className = "modelempty";
    empty.textContent = detectedModels.length
      ? "No models match your filter."
      : "Detected Gemini Live models will appear here once an API key is entered.";
    box.appendChild(empty);
    return;
  }
  items.forEach((m) => {
    const btn = document.createElement("button");
    btn.type = "button";
    btn.className = "modelitem" + (m.id === cur ? " selected" : "");
    btn.setAttribute("role", "option");
    const idEl = document.createElement("span");
    idEl.className = "mid";
    idEl.textContent = m.id;
    const metaEl = document.createElement("span");
    metaEl.className = "mmeta";
    metaEl.textContent = m.display_name || m.description || "Gemini Live model";
    btn.append(idEl, metaEl);
    btn.onclick = () => {
      $("modelInput").value = m.id;
      renderModels();
    };
    box.appendChild(btn);
  });
}

async function refreshModels(overrideKey) {
  const key = (overrideKey !== undefined ? overrideKey : $("key").value).trim();
  if (!key && !(D && D.key_hint)) {
    detectedModels = [];
    $("modelStatus").textContent = "Enter or save your API key to auto-detect Live models, or type any model ID.";
    renderModels();
    return;
  }
  $("modelStatus").textContent = "Detecting Gemini Live models from your API key…";
  $("refreshModels").disabled = true;
  try {
    const res = await api().list_models(key);
    detectedModels = (res && res.models) || [];
    if (res && res.ok && detectedModels.length) {
      $("modelStatus").textContent = `Detected ${detectedModels.length} Gemini Live model(s). Scroll & click any model to select it.`;
      const cur = $("modelInput").value.trim();
      if (!cur) $("modelInput").value = detectedModels[0].id;
    } else {
      $("modelStatus").textContent = (res && res.error) || "Could not detect Live models. You can still type a model ID manually.";
    }
  } catch (e) {
    $("modelStatus").textContent = "Model detection failed: " + e;
  } finally {
    $("refreshModels").disabled = false;
    renderModels();
  }
}

$("refreshModels").onclick = () => refreshModels();
$("modelFilter").addEventListener("input", renderModels);
$("modelInput").addEventListener("input", renderModels);
$("key").addEventListener("input", () => {
  clearTimeout(detectTimer);
  const v = $("key").value.trim();
  if (v.length >= 20) detectTimer = setTimeout(() => refreshModels(v), 550);
});

// ---------- save ----------
$("save").onclick = async () => {
  const [talk, keys] = $("talkSel").value.split(":");
  const res = await api().save_settings({
    live_model: $("modelInput").value.trim() || "gemini-live-2.5-flash-preview",
    auto_fallback: segValue("fallbackSeg") !== "off",
    confirm: segValue("confirmSeg"),
    hide_from_capture: segValue("captureSeg") !== "show",
    visual_grid: segValue("gridSeg") !== "off",
    speak_replies: segValue("speakSeg") !== "off",
    voice_name: $("voiceSel").value || "Aoede",
    talk, hold_keys: keys || D.hold_keys,
    input_device: $("micSel").value,
    key: $("key").value.trim(),
  });
  if (res && res.error) { $("err").textContent = res.error; if (res.tab) tab(res.tab); return; }
  api().close_settings();
};
$("cancel").onclick = $("x").onclick = () => api().close_settings();
document.addEventListener("keydown", (e) => { if (e.key === "Escape") api().close_settings(); });

// ---------- new versions ----------
let upTimer = null;
function showUpdate(u, checked) {
  clearTimeout(upTimer);
  $("upVersion").textContent = "Version " + u.version;
  $("upText").textContent = u.state === "downloading" ? `Downloading ${u.new}: ${u.percent}%`
    : u.state === "waiting" ? "Downloaded. It installs when Skyride has finished what it's doing."
    : u.state === "installing" ? "Installing. Skyride closes and opens again by itself."
    : u.error ? u.error
    : u.new ? `Skyride ${u.new} is out. Your key and settings stay.`
    : checked ? "You have the newest version." : "It tells you when there's a new one.";
  $("upGo").textContent = u.new ? "Update" : "Check for updates";
  $("upGo").dataset.new = u.new;
  $("upGo").disabled = !!u.state;
  if (u.state) upTimer = setTimeout(async () => showUpdate(await api().update_info()), 500);
}
$("upGo").onclick = async () => {
  $("upGo").disabled = true;
  if ($("upGo").dataset.new) {
    await api().start_update();
    upTimer = setTimeout(async () => showUpdate(await api().update_info()), 300);
  } else {
    $("upText").textContent = "Checking…";
    showUpdate(await api().check_update(), true);
  }
};

// ---------- first-run setup ----------
const BARS = 25;
let step = 0, micTimer = null, micSince = 0, levels = [];
$("meter").innerHTML = "<i></i>".repeat(BARS);

function setup(n) {
  step = n;
  api().setup_step(n);
  clearInterval(micTimer);
  $("welcome").hidden = false;
  document.querySelectorAll("#welcome [data-step]").forEach((s) => (s.hidden = +s.dataset.step !== n));
  document.querySelectorAll("#dots i").forEach((d, i) => d.classList.toggle("on", i === n - 1));
  if (n === 1) {
    $("wErr").textContent = "";
    $("wKey").placeholder = D.key_hint ? "Key saved. Paste a new one to replace it" : "Paste your API key";
    setTimeout(() => $("wKey").focus(), 150);
  }
  if (n === 2) {
    $("wMic").replaceChildren(...[...$("micSel").options].map((o) => o.cloneNode(true)));
    $("wMic").value = D.input_device || "";
    testMic();
  }
  if (n === 3) {
    $("tryTitle").dataset.kept = "";
    $("caps").innerHTML = "<kbd></kbd>".repeat(holdKeys().length);
    document.querySelectorAll("#caps kbd").forEach((k, i) => (k.textContent = holdKeys()[i]));
    tryProgress("idle");
  }
}
function endSetup() {
  step = 0;
  clearInterval(micTimer);
  $("welcome").hidden = true;
}
document.querySelectorAll("#welcome [data-go]").forEach((b) => (b.onclick = () => setup(+b.dataset.go)));
$("again").onclick = () => setup(1);

// 1: the key
$("wGo").onclick = async () => {
  const key = $("wKey").value.trim();
  if (!key && !D.key_hint) { $("wErr").textContent = "Paste your key first."; return; }
  const confirm = $("wAllow").checked ? "never" : D.confirm === "never" ? "risky" : D.confirm;
  const res = await api().save_settings({ key, confirm, quiet: true });
  if (res && res.error) { $("wErr").textContent = res.error; return; }
  $("wKey").value = "";
  D.confirm = confirm;
  D.key_hint = D.key_hint || "saved";
  setup(2);
};
$("wKey").addEventListener("keydown", (e) => { if (e.key === "Enter") $("wGo").onclick(); });

// 2: the microphone
function micSays(title, text, heard = false) {
  $("micTitle").textContent = title;
  $("micText").textContent = text;
  $("meter").classList.toggle("heard", heard);
  $("micGo").textContent = heard ? "Continue" : "Skip";
}
async function testMic() {
  clearInterval(micTimer);
  levels = Array(BARS).fill(0);
  $("micHelp").hidden = true;
  micSays("Say something", "Talk normally. The bars should move when you do.");
  await api().mic_test($("wMic").value);
  if (step !== 2) return;
  micSince = Date.now();
  micTimer = setInterval(showMic, 80);
}
async function showMic() {
  const m = await api().mic_state();
  if (!m || step !== 2) return;
  levels.push(m.level);
  levels.shift();
  const mid = (BARS - 1) / 2;                       // newest in the middle, moving outwards
  document.querySelectorAll("#meter i").forEach((bar, i) =>
    (bar.style.transform = `scaleY(${0.08 + 0.92 * levels[BARS - 1 - Math.round(Math.abs(i - mid))]})`));
  if (m.heard) {
    $("micHelp").hidden = true;
    micSays("I can hear you", "Your microphone works.", true);
  } else if (m.error || Date.now() - micSince > 6000) {
    $("micHelp").hidden = false;
    micSays(m.error ? "That microphone won't open" : "I can't hear you yet",
      m.error ? "Pick another one below, or close other apps that may be using it."
              : "Pick another microphone below, or check that this one isn't muted.");
  }
}
$("wMic").onchange = testMic;
$("micPrivacy").onclick = (e) => { e.preventDefault(); api().open_mic_privacy(); };
$("micGo").onclick = async () => {
  D.input_device = $("micSel").value = $("wMic").value;
  await api().save_settings({ input_device: D.input_device, quiet: true });
  setup(3);
};

// 3: a first request, for real
const holdKeys = () => (D.hold_keys || "ctrl+alt").split("+").map((k) => k[0].toUpperCase() + k.slice(1));
function tryProgress(state, text) {
  if (step !== 3) return;
  if (["ready", "idle"].includes(state) && $("tryTitle").dataset.kept) return;   // keep the outcome on show
  const busy = state === "listening", failed = state === "error";
  $("caps").classList.toggle("on", busy);
  $("tryKey").hidden = !failed;
  const how = D.talk === "hands_free" ? "Click the flower at the top of your screen" : `Hold ${holdKeys().join(" and ")}`;
  const [title, body] = failed ? ["That didn't work", text]
    : busy ? ["Listening", "Say “Open Notepad”, then let go."]
    : state === "thinking" ? ["Working on it", "Watch the flower at the top of your screen."]
    : state === "result" ? ["You're ready", text]
    : ["Try your first request", `${how} and say “Open Notepad”.`];
  $("tryTitle").dataset.kept = failed || state === "result" ? "1" : "";
  $("tryTitle").textContent = title;
  $("tryText").textContent = body;
}
$("tryGo").onclick = () => api().close_settings();

// Tell Python once the page has really been drawn (two frames), or after a moment regardless.
window.addEventListener("pywebviewready", () => {
  let told = false;
  const drawn = () => { if (!told) { told = true; api().settings_drawn(); } };
  requestAnimationFrame(() => requestAnimationFrame(drawn));
  setTimeout(drawn, 3000);
});
</script>
