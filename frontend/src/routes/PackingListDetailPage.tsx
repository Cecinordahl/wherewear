import { useCallback, useEffect, useState } from "react";
import { Link, useParams, useSearchParams } from "react-router-dom";
import { locationsApi, packingListsApi } from "../api/endpoints";
import type { PackingTrip, PackingTrips, Season } from "../types";
import { SEASON_LABELS } from "../types";
import { PencilIcon, TrashIcon } from "../components/Icons";
import { CategoryEnd, CategoryHeading, CategorySection, PackingDnd, PackingItemCard } from "../components/PackingDnd";
import { formatTripDate } from "../utils/date";
import { moveCategory, moveItem } from "../utils/packing";
import type { DropTarget } from "../utils/packing";

function todayIso(): string {
  const now = new Date();
  const pad = (n: number) => String(n).padStart(2, "0");
  return `${now.getFullYear()}-${pad(now.getMonth() + 1)}-${pad(now.getDate())}`;
}

export default function PackingListDetailPage() {
  const { locationId, season } = useParams<{ locationId: string; season: Season }>();
  const [locationName, setLocationName] = useState<string | null>(null);
  const [trips, setTrips] = useState<PackingTrips | null>(null);
  const [searchParams] = useSearchParams();
  // ?trip= preselects a list, e.g. when coming from the started lists on the overview.
  const [selectedId, setSelectedId] = useState<string | null>(searchParams.get("trip"));
  const [error, setError] = useState<string | null>(null);
  const [newItemNames, setNewItemNames] = useState<Record<string, string>>({});
  const [newCategoryName, setNewCategoryName] = useState("");
  const [creating, setCreating] = useState(false);
  const [newTripDate, setNewTripDate] = useState("");
  // What is being renamed: a category (item undefined) or an item within a category.
  const [editing, setEditing] = useState<{ category: string; item?: string; text: string } | null>(null);

  const applyTrips = useCallback((loaded: PackingTrips, selectId?: string) => {
    setTrips(loaded);
    setSelectedId((current) => {
      const wanted = selectId ?? current;
      const all = [...loaded.active, ...loaded.past];
      return all.some((t) => t.id === wanted) ? wanted! : loaded.active[0]?.id ?? null;
    });
  }, []);

  const loadTrips = async (selectId?: string) => {
    if (!locationId || !season) return;
    try {
      applyTrips(await packingListsApi.listTrips(locationId, season), selectId);
    } catch {
      setError("Klarte ikke å laste pakkelisten.");
    }
  };

  useEffect(() => {
    if (!locationId || !season) return;
    packingListsApi
      .listTrips(locationId, season)
      .then((loaded) => applyTrips(loaded))
      .catch(() => setError("Klarte ikke å laste pakkelisten."));
  }, [locationId, season, applyTrips]);

  // Lists can also change outside this page (e.g. an AI assistant via MCP),
  // so refresh whenever the user comes back to the tab.
  useEffect(() => {
    if (!locationId || !season) return;
    const refresh = () => {
      if (document.visibilityState !== "visible") return;
      packingListsApi
        .listTrips(locationId, season)
        .then((loaded) => applyTrips(loaded))
        .catch(() => {});
    };
    document.addEventListener("visibilitychange", refresh);
    window.addEventListener("focus", refresh);
    return () => {
      document.removeEventListener("visibilitychange", refresh);
      window.removeEventListener("focus", refresh);
    };
  }, [locationId, season, applyTrips]);

  useEffect(() => {
    if (!locationId) return;
    locationsApi
      .list()
      .then((locations) => setLocationName(locations.find((l) => l.id === locationId)?.name ?? null))
      .catch(() => {});
  }, [locationId]);

  const trip = trips ? [...trips.active, ...trips.past].find((t) => t.id === selectedId) ?? null : null;
  const readOnly = trip?.past ?? false;

  const replaceTrip = (updated: PackingTrip) => {
    setTrips((prev) =>
      prev && {
        active: prev.active.map((t) => (t.id === updated.id ? updated : t)),
        past: prev.past.map((t) => (t.id === updated.id ? updated : t)),
      }
    );
  };

  const persist = async (updated: PackingTrip) => {
    replaceTrip(updated);
    try {
      await packingListsApi.saveTrip(updated);
    } catch {
      setError("Klarte ikke å lagre endringen.");
    }
  };

  const updateCategories = (fn: (categories: PackingTrip["categories"]) => PackingTrip["categories"]) => {
    if (!trip) return;
    void persist({ ...trip, categories: fn(trip.categories) });
  };

  const toggleItem = (category: string, itemName: string) =>
    updateCategories((categories) =>
      categories.map((c) =>
        c.category !== category
          ? c
          : { ...c, items: c.items.map((i) => (i.name === itemName ? { ...i, checked: !i.checked } : i)) }
      )
    );

  const removeItem = (category: string, itemName: string) =>
    updateCategories((categories) =>
      categories.map((c) => (c.category !== category ? c : { ...c, items: c.items.filter((i) => i.name !== itemName) }))
    );

  const handleMove = (itemId: string, target: DropTarget) => {
    if (!trip) return;
    const item = trip.categories.flatMap((c) => c.items).find((i) => i.id === itemId);
    const destination = trip.categories.find((c) => c.category === target.category);
    if (!item || !destination) return;
    // Names are unique within a category.
    if (destination.items.some((i) => i.id !== itemId && i.name.toLowerCase() === item.name.toLowerCase())) {
      setError(`«${item.name}» finnes allerede i «${target.category}».`);
      return;
    }
    const moved = moveItem(trip.categories, itemId, target);
    const order = (categories: PackingTrip["categories"]) =>
      JSON.stringify(categories.map((c) => c.items.map((i) => i.id)));
    if (order(moved) === order(trip.categories)) return;
    setError(null);
    updateCategories(() => moved);
  };

  const handleMoveCategory = (category: string, beforeCategory: string | null) => {
    if (!trip) return;
    const moved = moveCategory(trip.categories, category, beforeCategory);
    if (moved.every((c, i) => c === trip.categories[i])) return;
    updateCategories(() => moved);
  };

  const addItem = (category: string) => {
    const name = (newItemNames[category] ?? "").trim();
    const existing = trip?.categories.find((c) => c.category === category);
    if (!name || existing?.items.some((i) => i.name.toLowerCase() === name.toLowerCase())) return;
    setNewItemNames((prev) => ({ ...prev, [category]: "" }));
    updateCategories((categories) =>
      categories.map((c) => (c.category !== category ? c : { ...c, items: [...c.items, { id: crypto.randomUUID(), name, checked: false }] }))
    );
  };

  const addCategory = () => {
    const name = newCategoryName.trim();
    if (!name || trip?.categories.some((c) => c.category.toLowerCase() === name.toLowerCase())) return;
    setNewCategoryName("");
    updateCategories((categories) => [...categories, { category: name, items: [] }]);
  };

  const saveEdit = () => {
    if (!editing) return;
    const { category, item, text } = editing;
    setEditing(null);
    const name = text.trim();
    if (!name || name === (item ?? category)) return;
    if (item === undefined) {
      if (trip?.categories.some((c) => c.category.toLowerCase() === name.toLowerCase())) return;
      updateCategories((categories) => categories.map((c) => (c.category !== category ? c : { ...c, category: name })));
    } else {
      const existing = trip?.categories.find((c) => c.category === category);
      if (existing?.items.some((i) => i.name !== item && i.name.toLowerCase() === name.toLowerCase())) return;
      updateCategories((categories) =>
        categories.map((c) =>
          c.category !== category ? c : { ...c, items: c.items.map((i) => (i.name === item ? { ...i, name } : i)) }
        )
      );
    }
  };

  const editKeys = (e: React.KeyboardEvent<HTMLInputElement>) => {
    if (e.key === "Enter") {
      e.preventDefault();
      saveEdit();
    } else if (e.key === "Escape") {
      setEditing(null);
    }
  };

  const removeCategory = (category: string) => {
    if (!confirm(`Fjerne «${category}» fra denne listen?`)) return;
    updateCategories((categories) => categories.filter((c) => c.category !== category));
  };

  const changeDate = async (tripDate: string) => {
    if (!trip) return;
    const date = tripDate || null;
    if (date && date < todayIso() && !confirm("Datoen er passert, så listen flyttes til «Tidligere turer». Fortsette?")) {
      return;
    }
    await persist({ ...trip, tripDate: date });
    // Re-sort, and if the date is now past, move it to history (a fresh list is created if needed).
    await loadTrips(trip.id);
  };

  const handleCreate = async () => {
    if (!locationId || !season) return;
    setError(null);
    try {
      const created = await packingListsApi.createTrip(locationId, season, newTripDate || null);
      setCreating(false);
      setNewTripDate("");
      await loadTrips(created.id);
    } catch {
      setError("Klarte ikke å opprette listen.");
    }
  };

  const handleReset = async () => {
    if (!trip) return;
    if (!confirm("Dette overskriver dine endringer med standardlisten + inventar. Fortsette?")) {
      return;
    }
    setError(null);
    try {
      replaceTrip(await packingListsApi.resetTrip(trip.id));
    } catch {
      setError("Klarte ikke å tilbakestille listen.");
    }
  };

  const handleDelete = async () => {
    if (!trip) return;
    if (!confirm(`Slette pakkelisten (${formatTripDate(trip.tripDate)})?`)) return;
    setError(null);
    try {
      await packingListsApi.deleteTrip(trip.id);
      setSelectedId(null);
      await loadTrips();
    } catch {
      setError("Klarte ikke å slette listen.");
    }
  };

  if (!season) {
    return null;
  }

  return (
    <div>
      <Link to="/packing-lists" className="card-subtitle">
        ← Pakkelister
      </Link>
      <h2 style={{ marginTop: "0.4rem" }}>
        {locationName ? `${locationName} · ` : ""}
        {SEASON_LABELS[season]}
      </h2>

      {error && <div className="error-banner">{error}</div>}

      {trips === null && <p className="empty-state">Laster …</p>}

      {trips && (
        <div className="row" style={{ flexWrap: "wrap", marginBottom: "0.75rem" }}>
          {trips.active.map((t) => (
            <button
              key={t.id}
              className={`btn ${t.id === selectedId ? "" : "secondary"}`}
              onClick={() => setSelectedId(t.id)}
            >
              {formatTripDate(t.tripDate)}
            </button>
          ))}
          {!creating && (
            <button className="btn secondary" onClick={() => setCreating(true)}>
              + Ny liste
            </button>
          )}
        </div>
      )}

      {creating && (
        <form
          className="card"
          onSubmit={(e) => {
            e.preventDefault();
            void handleCreate();
          }}
        >
          <p className="card-title">Ny pakkeliste</p>
          <p className="card-subtitle">Starter fra standardlisten for {SEASON_LABELS[season].toLowerCase()}.</p>
          <div className="row" style={{ marginTop: "0.5rem" }}>
            <input type="date" value={newTripDate} onChange={(e) => setNewTripDate(e.target.value)} />
            <button className="btn" type="submit">
              Opprett
            </button>
            <button className="btn secondary" type="button" onClick={() => setCreating(false)}>
              Avbryt
            </button>
          </div>
        </form>
      )}

      {trip && (
        <>
          <div className="row-between" style={{ margin: "0.75rem 0", flexWrap: "wrap", gap: "0.5rem" }}>
            {readOnly ? (
              <p className="card-subtitle" style={{ margin: 0 }}>
                Tidligere tur · {formatTripDate(trip.tripDate)}
              </p>
            ) : (
              <label className="row" style={{ alignItems: "center" }}>
                <span className="card-subtitle">Dato</span>
                <input
                  type="date"
                  value={trip.tripDate ?? ""}
                  onChange={(e) => void changeDate(e.target.value)}
                />
              </label>
            )}
            <div className="row">
              {!readOnly && (
                <button className="btn secondary" onClick={() => void handleReset()}>
                  Tilbakestill
                </button>
              )}
              <button className="btn danger" onClick={() => void handleDelete()}>
                Slett
              </button>
            </div>
          </div>

          {readOnly ? (
            trip.note && <p className="trip-note">{trip.note}</p>
          ) : (
            <textarea
              // Uncontrolled + keyed by trip so switching lists shows that list's note.
              key={trip.id}
              className="trip-note-input"
              rows={2}
              placeholder="Notat, f.eks. «Vanne blomster før avreise»"
              defaultValue={trip.note ?? ""}
              onBlur={(e) => {
                const note = e.target.value.trim() || null;
                if (note !== trip.note) void persist({ ...trip, note });
              }}
            />
          )}

          <PackingDnd categories={trip.categories} onMove={handleMove} onMoveCategory={handleMoveCategory}>
            {(target, beforeCategory) =>
              trip.categories.map((c, index) => (
                <CategorySection
                  key={c.category}
                  category={c.category}
                  dropBefore={beforeCategory === c.category}
                  dropAfter={beforeCategory === null && index === trip.categories.length - 1}
                >
                  <CategoryHeading category={c.category} readOnly={readOnly}>
                    {editing && editing.category === c.category && editing.item === undefined ? (
                      <input
                        type="text"
                        className="inline-edit"
                        autoFocus
                        value={editing.text}
                        onChange={(e) => setEditing({ ...editing, text: e.target.value })}
                        onBlur={saveEdit}
                        onKeyDown={editKeys}
                        aria-label="Nytt navn på kategori"
                      />
                    ) : (
                      <p className="category-title">{c.category}</p>
                    )}
                    {!readOnly && (
                      <div className="row" style={{ gap: 0, marginLeft: "auto" }}>
                        <button
                          className="icon-btn"
                          onClick={() => setEditing({ category: c.category, text: c.category })}
                          aria-label={`Endre navn på kategorien ${c.category}`}
                        >
                          <PencilIcon />
                        </button>
                        <button
                          className="icon-btn"
                          onClick={() => removeCategory(c.category)}
                          aria-label={`Fjern kategorien ${c.category}`}
                        >
                          <TrashIcon />
                        </button>
                      </div>
                    )}
                  </CategoryHeading>
                  {c.items.length > 0 && (
                    <ul className="item-cards">
                      {c.items.map((item) => (
                        <PackingItemCard
                          key={item.id ?? item.name}
                          item={item}
                          category={c.category}
                          readOnly={readOnly}
                          dropBefore={target?.category === c.category && target.beforeId !== null && target.beforeId === item.id}
                        >
                          <input
                            type="checkbox"
                            checked={item.checked}
                            disabled={readOnly}
                            onChange={() => toggleItem(c.category, item.name)}
                            id={`${c.category}-${item.name}`}
                          />
                          {editing && editing.category === c.category && editing.item === item.name ? (
                            <input
                              type="text"
                              className="inline-edit"
                              autoFocus
                              value={editing.text}
                              onChange={(e) => setEditing({ ...editing, text: e.target.value })}
                              onBlur={saveEdit}
                              onKeyDown={editKeys}
                              aria-label="Nytt navn"
                            />
                          ) : (
                            <label htmlFor={`${c.category}-${item.name}`}>
                              {item.quantity ? `${item.quantity} × ` : ""}
                              {item.name}
                              {item.note && <span className="card-subtitle"> · {item.note}</span>}
                            </label>
                          )}
                          {!readOnly && (
                            <div className="row" style={{ gap: 0 }}>
                              <button
                                className="icon-btn"
                                onClick={() => setEditing({ category: c.category, item: item.name, text: item.name })}
                                aria-label="Endre"
                              >
                                <PencilIcon />
                              </button>
                              <button
                                className="icon-btn"
                                onClick={() => removeItem(c.category, item.name)}
                                aria-label="Fjern"
                              >
                                <TrashIcon />
                              </button>
                            </div>
                          )}
                        </PackingItemCard>
                      ))}
                    </ul>
                  )}
                  {!readOnly && (
                    <CategoryEnd
                      category={c.category}
                      dropHere={target?.category === c.category && target.beforeId === null}
                    >
                      <form
                        className="row"
                        style={{ marginTop: "0.4rem" }}
                        onSubmit={(e) => {
                          e.preventDefault();
                          addItem(c.category);
                        }}
                      >
                        <input
                          type="text"
                          placeholder="Legg til …"
                          value={newItemNames[c.category] ?? ""}
                          onChange={(e) => setNewItemNames((prev) => ({ ...prev, [c.category]: e.target.value }))}
                        />
                        <button className="btn secondary" type="submit">
                          +
                        </button>
                      </form>
                    </CategoryEnd>
                  )}
                </CategorySection>
              ))
            }
          </PackingDnd>

          {!readOnly && (
            <form
              className="category-section"
              onSubmit={(e) => {
                e.preventDefault();
                addCategory();
              }}
            >
              <p className="category-title">Ny kategori</p>
              <div className="row">
                <input
                  type="text"
                  placeholder="F.eks. Kveldsantrekk"
                  value={newCategoryName}
                  onChange={(e) => setNewCategoryName(e.target.value)}
                />
                <button className="btn secondary" type="submit">
                  +
                </button>
              </div>
            </form>
          )}
        </>
      )}

      {trips && trips.past.length > 0 && (
        <div className="category-section" style={{ marginTop: "2rem" }}>
          <p className="category-title">Tidligere turer</p>
          <div className="row" style={{ flexWrap: "wrap" }}>
            {trips.past.map((t) => (
              <button
                key={t.id}
                className={`btn ${t.id === selectedId ? "" : "secondary"}`}
                onClick={() => setSelectedId(t.id)}
              >
                {formatTripDate(t.tripDate)}
              </button>
            ))}
          </div>
        </div>
      )}
    </div>
  );
}
