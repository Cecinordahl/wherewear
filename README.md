# Wherewear

Track what you have at each of your places (Spania, Bergen, Fjellet), and generate editable packing lists per location + season.

Monorepo:
- `backend/` — Java 21 + Spring Boot REST API (Maven)
- `frontend/` — React + TypeScript (Vite), deployed to `wherewear.vercel.app`
- `firestore.rules`, `firestore.indexes.json`, `firebase.json` — Firestore config, deployed via the Firebase CLI

This README is written assuming you're solid on Java/Spring and React/TS but newer to the deploy/scripting side, so every command below is meant to be copy-pasteable.

---

## 1. Create your Firebase project (do this first)

Everything else needs this. Firebase gives you both the Firestore database and the Auth (login) system, on the free "Spark" plan.

1. Go to [console.firebase.google.com](https://console.firebase.google.com) and sign in with your Google account.
2. Click **Add project** → name it `wherewear` (or anything you like) → you can disable Google Analytics for this project (not needed) → **Create project**.
3. In the left sidebar, click **Build → Firestore Database** → **Create database** → choose a location close to you (e.g. `eur3 (europe-west)`) → start in **production mode** (our security rules, below, handle access control) → **Enable**.
4. In the left sidebar, click **Build → Authentication** → **Get started** → under **Sign-in method**, enable **Google** as a sign-in provider → **Save**.
5. Click the gear icon next to "Project Overview" → **Project settings**. Under **Your apps**, click the **</>** (web) icon → nickname it `wherewear-web` → **Register app**. You'll see a `firebaseConfig` object — you'll need these values for the frontend `.env` in step 3.
6. Still in Project settings, go to the **Service accounts** tab → **Generate new private key** → confirm. This downloads a JSON file. **Never commit this file** — it's already covered by `.gitignore`. You'll use its contents for the backend in step 2.

---

## 2. Run the backend locally

**Prerequisites:** Java 21 and Maven. Check with:
```bash
java -version
mvn -version
```
If you don't have them, install via [SDKMAN](https://sdkman.io/) (`sdk install java 21-tem && sdk install maven`) or Homebrew (`brew install openjdk@21 maven`).

1. Save the service-account JSON file you downloaded in step 1.6 somewhere outside the repo, e.g. `~/secrets/wherewear-firebase.json`.
2. From the `backend/` directory, run with that file's path as an env var:
   ```bash
   cd backend
   FIREBASE_SERVICE_ACCOUNT_PATH=~/secrets/wherewear-firebase.json mvn spring-boot:run
   ```
3. The API is now running at `http://localhost:8080`. Try `curl http://localhost:8080/api/locations` — you should get a `401` (expected, since you haven't sent an auth token yet — that confirms the server is up and the filter is working).

To just compile without running: `mvn -DskipTests package`. To run the unit tests: `mvn test`.

---

## 3. Run the frontend locally

**Prerequisites:** Node.js (18+) and npm.

1. From the `frontend/` directory, copy the env template and fill it in with the `firebaseConfig` values from step 1.5:
   ```bash
   cd frontend
   cp .env.example .env
   ```
   Edit `.env` and paste in `VITE_FIREBASE_API_KEY`, `VITE_FIREBASE_AUTH_DOMAIN`, etc. Leave `VITE_API_BASE_URL=http://localhost:8080` as-is for local dev.
2. Install dependencies and start the dev server:
   ```bash
   npm install
   npm run dev
   ```
3. Open the printed local URL (usually `http://localhost:5174`). Sign in with Google — this creates your `users/{uid}` document and seeds your starter category templates automatically on first sign-in.

---

## 4. Opening in IntelliJ

Open the repo root (`wherewear/`) as the IntelliJ project. IntelliJ should detect `backend/pom.xml` and offer to import it as a Maven module — accept that. The `frontend/` folder can stay as a plain directory (IntelliJ's JS support will pick up `package.json` for basic editing support); you'll run `npm run dev` from a terminal rather than through IntelliJ's run configurations.

---

## 5. Deploying Firestore security rules

The rules in `firestore.rules` restrict every read/write to `request.auth.uid == resource.data.userId` — this is the concrete access-control mitigation mentioned in the GDPR notes below. Deploy them once (and again any time you edit `firestore.rules`):

```bash
npm install -g firebase-tools   # one-time, global CLI install
firebase login                  # opens a browser to sign in
firebase use --add              # pick your wherewear Firebase project, alias it "default"
firebase deploy --only firestore
```

---

## 6. Deploying the backend (self-hosted: Coolify + Cloudflare Tunnel)

The backend runs on a home server under [Coolify](https://coolify.io), exposed to the internet through a Cloudflare Tunnel - no open ports at home. (It used to run on Render's free tier; that's gone, along with the cold starts.)

1. **Coolify → New Resource → Application**, source **GitHub App** (`coolify-cnordahl`), repo `Cecinordahl/wherewear`, branch `main`.
   - Use the GitHub App, not "Public Repository": only the App gets push webhooks, so only it can deploy on push. The App also needs repository access to this repo (github.com/settings/installations → Configure).
   - For push-to-deploy, GitHub must be able to reach Coolify's webhook endpoint, so the Coolify dashboard needs a public hostname too (e.g. `coolify.cnordahl.com` through the tunnel), set as **Settings → Instance's Domain**. If you put Cloudflare Access in front of it, exempt `/webhooks/*`.
2. **Build pack:** Dockerfile. **Base directory:** `/backend`. **Dockerfile:** `/Dockerfile`. **Port:** `8080`.
3. **Environment Variables** (runtime, not build-time):
   - `FIREBASE_SERVICE_ACCOUNT_JSON` - the **entire contents** of the service-account JSON file from step 1.6, as a single value.
   - `WHEREWEAR_ALLOWED_ORIGINS` - `https://wherewear.vercel.app`
   - `SERPAPI_API_KEY` - optional, product photo lookup (step 8).
   - `GEMINI_API_KEY` - optional, receipt/photo import (step 10) and semantic search (step 11).
   - `WHEREWEAR_MCP_API_KEYS` - optional, Claude connector (step 11).
4. **Domain:** `https://wherewear-api.cnordahl.com`, routed by a Cloudflare Tunnel public hostname to the Coolify proxy. Deploy, then check `https://wherewear-api.cnordahl.com/api/health`.

The frontend's `BackendWakeGate` (polls `/api/health` after sign-in) was built for Render's sleeping free tier. It's harmless on an always-on server - it passes on the first poll.

---

## 7. Deploying the frontend to Vercel (free tier)

1. Go to [vercel.com/new](https://vercel.com/new) and import the same GitHub repo.
2. Set **Root Directory** to `frontend`.
3. Set the **Project Name** to `wherewear` — this is what makes the deployed URL `wherewear.vercel.app`.
4. Under **Environment Variables**, add all the `VITE_FIREBASE_*` values from your `.env`, plus:
   - `VITE_API_BASE_URL` = the backend URL from step 6.4 (`https://wherewear-api.cnordahl.com`)
5. Deploy.
6. Back in the Firebase console → **Authentication → Settings → Authorized domains**, add `wherewear.vercel.app` (Google sign-in only works from authorized domains).

---

## API overview

Base URL: backend root. All `/api/**` routes require `Authorization: Bearer <Firebase ID token>`.

| Method | Path | Purpose |
|---|---|---|
| GET/POST | `/api/locations` | list / create locations |
| PUT/DELETE | `/api/locations/{id}` | update / delete a location |
| GET | `/api/locations/{locationId}/items` | inventory at a location |
| POST | `/api/items` | add an inventory item |
| PUT/DELETE | `/api/items/{id}` | update / delete an inventory item |
| PUT | `/api/items/{id}/photo` | attach a found product photo to an item |
| PUT | `/api/items/{id}/photo-data` | set your own (browser-resized JPEG) photo on an item, or `null` to remove it |
| POST | `/api/product-lookup/by-text` | search for a product by name/description |
| POST | `/api/product-lookup/by-photo` | search for a product by uploaded photo (multipart) |
| GET | `/api/categories?locationType=FLIGHT\|CABIN` | category list for that location type (built-in + any you've added) |
| POST | `/api/categories` | add a custom category for a location type |
| GET | `/api/category-templates?locationType=...` | your template item lists |
| PUT | `/api/category-templates?locationType=...&category=...` | replace a template's item list |
| GET | `/api/packing-lists/{locationId}/{season}` | get (or first-time generate) a packing list |
| GET | `/api/packing-lists/trips/started` | current lists that have a date or have been edited |
| PUT | `/api/packing-lists/{locationId}/{season}` | save your edited list |
| POST | `/api/packing-lists/{locationId}/{season}/reset` | regenerate from templates + inventory |
| GET | `/api/search?q=...` | search inventory by name |
| POST | `/api/receipt-import?locationType=...` | extract candidate items from a receipt photo (multipart) |
| POST | `/api/photo-import?locationType=...` | identify the single clothing item in a photo (multipart) |
| GET/POST | `/api/shopping-list` | list / add shopping list items |
| PUT/DELETE | `/api/shopping-list/{id}` | update / delete a shopping list item |
| PUT | `/api/shopping-list/{id}/checked` | mark bought / not bought |
| GET/POST | `/api/custom-stores` | list / add your own stores (beyond the hardcoded starter list) |
| DELETE | `/api/custom-stores/{id}` | remove a store you added |

`season` is one of `VINTER`, `VAR`, `SOMMER`, `HOST` (ASCII names in the API/URLs; the frontend displays them as Vinter/Vår/Sommer/Høst).

---

## 8. Product photo lookup (optional)

Lets you find a real product photo for an item — by pasting/typing its name, or uploading a photo of it (e.g. an Instagram screenshot) — instead of taking your own picture. Tap the 📷 next to any inventory item that doesn't have a photo yet.

**How it works:** the backend calls [SerpAPI](https://serpapi.com) (Google Shopping for text search, Google Lens for photo search), you pick the right match from the results, and the backend fetches + compresses that photo and stores it directly on the item (as a small base64 JPEG in Firestore — not Firebase Storage, so this stays on the free Spark plan; storing images inline like this is a deliberate MVP shortcut, fine at the scale of one wardrobe).

For the photo-search path specifically, since SerpAPI's Google Lens engine needs a public URL (not a raw upload), your photo is briefly relayed through [0x0.st](https://0x0.st), a free anonymous file host, just long enough for SerpAPI to fetch it. It's a small third-party service (not Google-grade reliability), and the photo is technically public at an unguessable URL for a few seconds — worth knowing since it's your photo, however briefly public.

**Setup:**
1. Go to [serpapi.com](https://serpapi.com) → sign up (free) → **Your Account** → copy your **API Key**.
2. Locally: add it to your backend run command, e.g.
   ```bash
   FIREBASE_SERVICE_ACCOUNT_PATH=~/secrets/wherewear-firebase.json SERPAPI_API_KEY=your-key-here mvn spring-boot:run
   ```
3. In Coolify: add `SERPAPI_API_KEY` as an environment variable (see step 6.3 above).

**Free-tier limit:** 100 searches/month total (text + photo searches share the same pool). Without a key configured, the feature just shows a friendly "not set up yet" message — everything else in the app works fine regardless.

---

## 9. Shopping list ("Handleliste")

A simple "need to buy" list, separate from inventory. The **"Hvor skal det kjøpes?"** dropdown answers both "where" and "how", in three visually separate groups: **Bestilling** (Online), **Standard** (Hjemme, Hvor som helst), and **Steder** (your real locations) — Online and Hjemme are fixed convenience defaults, not real entries in Steder. The list groups into three sections in this order: **Bestilles på nett**, **Kjøpes hjemme**, **Kjøpes på destinasjonen**.

For **Online** items (e.g. a steamer from Amazon Spain that needs lead time to arrive), you either set a **trip date** + **lead time in days** (the app computes an "order by" date, and a banner appears at the top once that date arrives), or check **"Vet ikke når jeg reiser ennå"** if you don't know yet — the item stays flagged with "⚠️ Mangler dato for påminnelse" until you come back and add one. Tap **📅** on any item with a date set to download a calendar reminder (`.ics`) with a built-in alarm — opening the downloaded file adds it straight to Calendar (Apple/Google/Outlook all support this) and fires a real notification on the order-by date. There's no public API to add directly to Apple's Reminders app from a website, so this targets Calendar instead — same practical result (a notification at the right time).

Any item can also optionally have a **Butikk** (store) and a direct **product link**. The store field is a custom searchable dropdown (`frontend/src/components/StoreAutocomplete.tsx`) — native `<datalist>` was tried first but is unreliable on iOS Safari, hence the custom component. It searches a small hardcoded starter list (`frontend/src/stores.ts`) merged with stores **you've** added, persisted server-side via `/api/custom-stores` (so the list grows the more you use it, and syncs across devices). Typing a name that matches nothing offers **"➕ Legg til «name» som ny butikk"**, with an optional homepage URL field — adding the URL is worth doing, since it's what makes the product search below actually reliable for that store. Picking a known/saved store auto-attaches its homepage as a 🔗 link on the item.

Once you've entered both an item name and a store, a **"🔍 Søk etter produktlenke"** button appears. When the store's URL is known, this searches Google (not Shopping) scoped to that store's site (`site:domain.com`) — Google Shopping only covers retailers in Google's own Shopping Graph, so it can come back empty for smaller/regional stores (e.g. Clas Ohlson) even when the product is right there on their site; a site-scoped regular search is far more reliable. Without a known store URL, it falls back to a generic Shopping search of "item + store name" (best-effort). Pick a result to fill in the product link automatically, or paste the exact URL into "Lenke til akkurat denne varen" if you already have it (that field always takes priority when set). This reuses the same SerpAPI setup as the [product photo lookup](#8-product-photo-lookup-optional) and shares its 100/month free-tier quota — see step 8.

No setup needed for the store-name autocomplete, adding your own stores, or manual link paste. The "search for product link" button needs the same `SERPAPI_API_KEY` as step 8.

---

## 10. Receipt import (optional)

Lets you bulk-add inventory items from a photo of a receipt instead of typing each one in by hand. From a location's page, tap **"📄 Importer fra kvittering"** → take/upload a photo → the backend sends it to Gemini (Google's vision-capable LLM) asking it to list every purchased item with a clean name and the best-fitting category from that location's actual category list → you get an editable review screen. Every row defaults to the location you started from; you can rename an item, change its category, move it to a **different** location, or remove it entirely before tapping **"Legg til N varer"** to bulk-save.

**Why Gemini and not Claude/GPT-4V:** Google AI Studio's Gemini API has a genuinely free tier, keeping this consistent with the rest of the app's free-tier integrations — a Claude/OpenAI vision call would work just as well technically, but costs real money per receipt.

**Setup:**
1. Go to [aistudio.google.com](https://aistudio.google.com) → sign in → **Get API key** → create one (free).
2. Locally: add it to your backend run command, e.g.
   ```bash
   FIREBASE_SERVICE_ACCOUNT_PATH=~/secrets/wherewear-firebase.json GEMINI_API_KEY=your-key-here mvn spring-boot:run
   ```
3. In Coolify: add `GEMINI_API_KEY` as an environment variable (see step 6.3 above).

**Notes:** extraction quality depends on photo clarity and receipt layout - expect to correct a name or category occasionally, same "best-effort, you confirm" spirit as the other AI-assisted features. The model id is configurable via `GEMINI_MODEL` (defaults to `gemini-flash-latest`, Google's rolling alias for the current recommended flash model) in case Google ever retires that alias too - it already retired two pinned model names in 2026 (`gemini-2.0-flash`, then `gemini-2.5-flash`), which is why this now uses the alias instead of a version-pinned id. If you ever see a "Gemini request failed: 404" error, that's this - check [ai.google.dev/gemini-api/docs/models](https://ai.google.dev/gemini-api/docs/models) for the current model list and set `GEMINI_MODEL` accordingly. Without a key configured, the feature shows a friendly "not set up yet" message — everything else in the app works fine regardless.

### Photo import

Same idea, but from photos of the clothes themselves - **one item per photo**. From a location's page, tap **"Importer fra bilder"** → pick as many photos as you like. Each photo is resized in the browser (900px, JPEG) and sent to `/api/photo-import`, which asks Gemini for a Norwegian name (colour + type), the best-fitting category and, if a logo is visible, the brand. Rows fill in one at a time on the same review screen as receipt import, and **the photo is saved as the item's picture** (inline `photoDataUrl`, same as product-photo lookup).

Photos are identified **one at a time** to stay within Gemini's free-tier rate limit (roughly 10 per minute), with a longer wait-and-retry if it says it's overloaded - so 30 photos takes a few minutes. A photo that fails can be retried or filled in by hand. Uses the same `GEMINI_API_KEY` - no extra setup.

---

## 11. Claude connector (MCP) (optional)

Exposes your inventory to Claude as a custom connector, so Claude can make a packing list that skips what's already at the destination ("what do I have in Bergen?") and keep the inventory up to date ("add a rain jacket in Bergen").

- Endpoint: `POST /mcp` - MCP Streamable HTTP, **stateless** (no sessions, survives redeploys).
- Read tools: `list_locations`, `list_items(location, category?)`. Items come back grouped by category with their ids, a `hasPhoto` flag and the location's valid categories - **without photos**, which would flood Claude's context.
- `show_items(location)` - **MCP App**: Claude renders an interactive photo grid of the location's items (category chips, tap to enlarge) right in the chat. The tool result carries the item list without photos; the grid then loads photos itself through the app-only `get_item_thumbnails` tool (`_meta.ui.visibility: ["app"]`, hidden from the model), so photos never enter the model's context. View source: `mcp-app/src/` (vanilla JS + the official `@modelcontextprotocol/ext-apps` SDK). `cd mcp-app && npm ci && npm run build` bundles it into one self-contained file, `backend/src/main/resources/mcp-apps/item-grid.html` - **generated, commit it after rebuilding** (the Docker build doesn't run Node). Inline it shows 6 items plus "Vis alle", which asks Claude for fullscreen (inline height is capped, especially on mobile). Hosts without MCP Apps support get a text summary.
- `search_items(query, location?, limit?)`: **semantic search** - finds items by meaning ("noe varmt og pent", "regntøy", "ting til trening på hytta"), Norwegian or English, with a 0-1 similarity score. Uses Gemini embeddings (`gemini-embedding-001`, 768 dims, same `GEMINI_API_KEY`). Vectors live in the `itemEmbeddings` collection (doc id = item id) and are kept in sync **lazily**: each search embeds new or changed items (detected by a hash of the embedded text, or a model change) and deletes vectors of deleted items, then ranks by cosine similarity in memory. No vector index to provision, and the item write path doesn't know search exists. Fine at personal scale (hundreds of items); revisit with Firestore vector search if that ever grows. The first search after deploy embeds everything, so it's a bit slower. Override the model with `GEMINI_EMBEDDING_MODEL` / `GEMINI_EMBEDDING_DIMENSIONS`; changing either just re-embeds on the next search.
- `get_item_photos(item_ids)`: up to 6 photos per call as MCP image content, each labelled with the item, so Claude can actually see items (outfit suggestions, telling similar items apart).
- Edit tools: `add_item`, `update_item` (partial - only sent fields change), `move_item`, `delete_item` (marked destructive, so Claude confirms first). Categories must already exist for the location's type - the tools reject unknown ones instead of creating categories from model output. Add new categories in the app.
- Packing list tools (one list = location + season + optional date, same data the web app shows):
  - `list_packing_lists(location?, season?)` - read-only (never auto-creates a list, unlike the web app's list endpoint).
  - `create_packing_list(location, season, date?, note?)` - creates an **empty** list; the assistant fills it.
  - `add_packing_items(list_id, items[{category, name, quantity?, note?, item_id?}])` - batch (max 200); unknown categories are created, duplicates in the same category are skipped and reported; `item_id` must be one of the user's items.
  - `get_packing_list(id)`, `update_packing_item(id, name?, quantity?, note?, checked?)`, `remove_packing_items(ids)`.
  - `reset_packing_list(id)` - **only unchecks** items (unlike the app's «Tilbakestill», which regenerates the list).
  - `delete_packing_list(id)` - destructive; the description tells Claude to confirm first.
  - Seasons accept the app labels (Vinter, Vår, Sommer, Høst) or the enum names, any case. Packing items now carry an `id`, `quantity`, `note` and inventory link; older items get an id the first time they're read. The web page refetches when the tab regains focus, so MCP changes show up when you switch back.
- Code: `mcp/` (server wiring, `WardrobeMcpTools` for reads, `WardrobeEditMcpTools` for edits, `ItemGridApp` for the photo grid) and `security/McpAuthFilter` + `McpCredentialResolver`.

**Auth - personal API key ("option A").** Claude can't get a Firebase ID token, so `/mcp` has its own guard. Only a SHA-256 **hash** of the key is configured - the key itself lives only in Claude's connector URL.

1. Generate a key and its hash:
   ```bash
   KEY=$(openssl rand -hex 32); echo "key:  $KEY"
   echo -n "$KEY" | sha256sum | cut -d' ' -f1
   ```
2. Find your Firebase uid: Firebase console → **Authentication → Users** → *User UID* column.
3. In Coolify, add the env var to the backend and redeploy:
   ```
   WHEREWEAR_MCP_API_KEYS=<sha256-hash>:<firebase-uid>
   ```
   (Comma-separate several `hash:uid` pairs to rotate keys without downtime.)
4. In Claude: **Settings → Connectors → Add custom connector** → URL `https://<your-backend-domain>/mcp?key=<KEY>`.

The key is accepted as `Authorization: Bearer <key>` or as the `key` query parameter - Claude's connector form only takes a URL, so the query parameter is what Claude uses. Trade-off: query strings can end up in proxy access logs (Cloudflare, Coolify's Traefik). Fine for a personal tool; rotate the key if a log leaks.

**Moving to OAuth later ("option B").** Write a second `McpCredentialResolver` that validates an OAuth access token, make it the active bean, and add the `/.well-known/oauth-protected-resource` metadata endpoint Claude uses to discover the authorization server. `McpAuthFilter`, the tools and everything else stay as they are.

**Verify after deploy:**
```bash
curl -s -X POST "https://<your-backend-domain>/mcp" \
  -H "Authorization: Bearer $KEY" -H "Content-Type: application/json" \
  -H "Accept: application/json, text/event-stream" \
  -d '{"jsonrpc":"2.0","id":1,"method":"tools/list","params":{}}'
```
Expect a JSON list with the tools (`get_item_thumbnails` is listed too; Claude hides it from the model). A `401` means the hash/uid env var is missing or wrong.

---

## GDPR / privacy notes

*Not legal advice — flagging what I see and how the code addresses it, so you can decide if you want a lawyer's opinion before inviting others.*

- **Legal basis**: the data here (clothing/gear item names, tied to a location) is personal data under GDPR but not a special category. For a personal utility tool you use yourself, **legitimate interest** (or, once you invite others and they explicitly opt in, **contract necessity** for providing the service they signed up for) is the applicable basis. Nothing here is sensitive-category data (health, political views, etc.), so the higher bar for special-category processing doesn't apply.
- **Access control (implemented)**: `firestore.rules` enforces `request.auth.uid == resource.data.userId` on every collection, so one user's data is never readable or writable by another, even via a compromised or malicious frontend. This only protects **direct Firestore access** — since all client traffic actually goes through the Spring Boot backend (using the Admin SDK, which bypasses rules by design), the backend's own per-request auth check (`FirebaseAuthFilter` + ownership checks in each service) is the real enforcement point today. Keep the rules deployed anyway as defense-in-depth for if you ever add direct client-to-Firestore reads.
- **Privacy notice**: not needed for solo use. **Before inviting friends**, add a short privacy notice (what's collected, why, that it's not shared between accounts, how to request deletion) — a simple static page is enough at this scale; you don't need a cookie banner since there's no tracking/analytics here.
- **Data deletion**: there's currently no "delete my account and all my data" endpoint. Flag this as a **before-you-invite-others checklist item** — worth adding a `DELETE /api/me` that cascades through locations/items/templates/packingLists for that `userId`, since GDPR gives users a right to erasure once more than one person's data is involved.
- **Data minimization**: the model stores what's needed (item names, categories, locations, and now optionally a product photo) — no location coordinates, no tracking.
- **Third-party data flow (receipt/photo import)**: receipt and clothing photos are sent to Google's Gemini API for identification. Note that on Gemini's free tier Google may use submitted content to improve its products.
- **Third-party data flow (Claude connector)**: when the MCP connector is enabled, item names, brands, categories and location names are sent to Anthropic whenever Claude calls the tools. Photos are sent only when Claude calls `get_item_photos`, and only for the items it asks for. Opt-in: nothing flows unless `WHEREWEAR_MCP_API_KEYS` is set and the connector is added in Claude.
- **Third-party data flow (semantic search)**: when Claude calls `search_items`, item names, brands, categories and location names, plus the search text, are sent to Google's Gemini API to compute embeddings. Photos are never sent. The resulting vectors are stored in `itemEmbeddings`; they're derived data and can be deleted at any time (they're rebuilt on the next search). Note that on Gemini's free tier Google may use the submitted content to improve its products - use a paid key if that matters.
- **Third-party data flow (product photo lookup)**: using the optional photo-search feature sends the photo to SerpAPI (and briefly, to the anonymous file host 0x0.st) — both outside Google's ecosystem. This is opt-in per item (only triggered when you tap 📷) and only relevant once this feature is in use; worth knowing if you ever write a privacy notice for other users.

---

## What's not built yet (by design, per MVP scope)

- Taking/uploading your own photos of items (only found-product photos, via the lookup feature, are supported)
- Sharing/inviting friends (data model supports multi-user via `userId`, but there's no invite UI)
- In-app or push notifications (reminders work via exporting a Calendar event instead — see "Shopping list" section)
- Account deletion endpoint (see GDPR notes above)
