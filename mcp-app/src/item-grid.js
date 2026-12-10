// WhereWear item grid - MCP App view (official @modelcontextprotocol/ext-apps SDK).
//
// Data flow: the host pushes show_items' result (item list, no photos) via
// ontoolresult; the view then loads photos in batches through the app-only
// get_item_thumbnails tool, so photos never pass through the model's context.
//
// Inline mode shows a preview (the host caps inline height and clips the
// rest, and on mobile the conversation owns vertical scrolling); "Vis alle"
// asks the host for fullscreen, where the full list scrolls.

import { App, applyDocumentTheme, applyHostFonts, applyHostStyleVariables } from "@modelcontextprotocol/ext-apps";

const INLINE_LIMIT = 6;
const PHOTO_BATCH = 6;

const state = {
  location: "",
  items: [],
  categories: [],
  active: null,
  photos: {},
  displayMode: "inline",
  canFullscreen: false,
};

const $ = (id) => document.getElementById(id);
const app = new App({ name: "WhereWear item grid", version: "2.0.0" }, { availableDisplayModes: ["inline", "fullscreen"] });

// ---- host context: theme, styles, display mode, safe areas ----

function applyHostContext(context) {
  if (!context) return;
  if (context.theme) applyDocumentTheme(context.theme);
  if (context.styles?.variables) applyHostStyleVariables(context.styles.variables);
  if (context.styles?.css?.fonts) applyHostFonts(context.styles.css.fonts);
  if (context.availableDisplayModes) state.canFullscreen = context.availableDisplayModes.includes("fullscreen");
  if (context.displayMode) state.displayMode = context.displayMode;
  const insets = context.safeAreaInsets;
  if (insets) {
    const root = $("root");
    root.style.paddingTop = `${12 + (insets.top || 0)}px`;
    root.style.paddingRight = `${12 + (insets.right || 0)}px`;
    root.style.paddingBottom = `${12 + (insets.bottom || 0)}px`;
    root.style.paddingLeft = `${12 + (insets.left || 0)}px`;
  }
}

// ---- rendering ----

function visibleItems() {
  return state.active ? state.items.filter((item) => item.category === state.active) : state.items;
}

function render() {
  const all = visibleItems();
  const inlinePreview = state.displayMode !== "fullscreen" && state.canFullscreen && all.length > INLINE_LIMIT;
  const shown = inlinePreview ? all.slice(0, INLINE_LIMIT) : all;

  $("title").textContent = state.location ? `Inventar i ${state.location}` : "WhereWear";
  $("count").textContent = `${all.length} ting`;

  const chips = $("chips");
  chips.replaceChildren(...[null, ...state.categories].map((category) => {
    const chip = document.createElement("button");
    chip.className = "chip";
    chip.textContent = category ?? "Alle";
    chip.setAttribute("aria-pressed", String(state.active === category));
    chip.onclick = () => {
      state.active = category;
      render();
    };
    return chip;
  }));

  $("grid").replaceChildren(...shown.map(card));

  const more = $("more");
  more.hidden = !inlinePreview;
  more.textContent = `Vis alle (${all.length})`;

  $("status").textContent = state.items.length && !all.length ? "Ingenting i denne kategorien." : "";
}

function card(item) {
  const button = document.createElement("button");
  button.className = "card";
  const thumb = document.createElement("div");
  thumb.className = "thumb";
  const photo = state.photos[item.id];
  if (photo) {
    const img = document.createElement("img");
    img.src = photo;
    img.alt = item.name;
    thumb.appendChild(img);
  } else {
    thumb.textContent = (item.name || "?").charAt(0).toUpperCase();
    if (item.hasPhoto && !(item.id in state.photos)) thumb.classList.add("loading");
  }
  const meta = document.createElement("div");
  meta.className = "meta";
  const name = document.createElement("div");
  name.className = "name";
  name.textContent = item.name;
  const brand = document.createElement("div");
  brand.className = "brand";
  brand.textContent = item.brand || "";
  meta.append(name, brand);
  button.append(thumb, meta);
  button.onclick = () => openDetail(item);
  return button;
}

function openDetail(item) {
  const photo = state.photos[item.id];
  if (!photo) return;
  $("detail-img").src = photo;
  $("detail-img").alt = item.name;
  $("detail-caption").textContent = [item.name, item.brand, item.category].filter(Boolean).join(" · ");
  $("detail").classList.add("open");
}
$("detail").onclick = () => $("detail").classList.remove("open");

$("more").onclick = async () => {
  try {
    const result = await app.requestDisplayMode({ mode: "fullscreen" });
    state.displayMode = result?.mode ?? state.displayMode;
  } catch {
    // Host refused: fall back to showing everything inline.
    state.canFullscreen = false;
  }
  render();
};

// ---- photos: app-only tool, small batches, best effort ----

async function loadPhotos() {
  const ids = state.items.filter((item) => item.hasPhoto).map((item) => item.id);
  for (let start = 0; start < ids.length; start += PHOTO_BATCH) {
    const batch = ids.slice(start, start + PHOTO_BATCH);
    try {
      const result = await app.callServerTool({ name: "get_item_thumbnails", arguments: { item_ids: batch } });
      const photos = result?.structuredContent?.photos ?? {};
      for (const id of batch) state.photos[id] = photos[id] ?? null;
    } catch {
      for (const id of batch) state.photos[id] = null;
    }
    render();
  }
}

// ---- host events (registered before connect so the first result isn't missed) ----

app.ontoolresult = (result) => {
  const data = result?.structuredContent;
  if (!data || result.isError) {
    $("status").textContent = result?.content?.[0]?.text ?? "Fant ikke inventaret.";
    return;
  }
  state.location = data.location;
  state.items = data.items ?? [];
  state.categories = [...new Set(state.items.map((item) => item.category))].sort((a, b) => a.localeCompare(b, "no"));
  state.active = null;
  state.photos = {};
  render();
  loadPhotos();
};

app.onhostcontextchanged = (context) => {
  applyHostContext(context);
  render();
};

app.onteardown = async () => ({});

app.connect()
  .then(() => {
    applyHostContext(app.getHostContext());
    render();
  })
  .catch(() => {
    $("status").textContent = "Klarte ikke å koble til Claude.";
  });
