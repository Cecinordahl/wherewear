import { useEffect, useState } from "react";
import { Link } from "react-router-dom";
import { locationsApi, packingListsApi } from "../api/endpoints";
import type { Location, PackingTrip } from "../types";
import { SEASON_LABELS, SEASONS } from "../types";
import { formatTripDate } from "../utils/date";

export default function PackingListsPage() {
  const [locations, setLocations] = useState<Location[] | null>(null);
  const [started, setStarted] = useState<PackingTrip[]>([]);
  const [startedFailed, setStartedFailed] = useState(false);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    // Wait for both so the page doesn't jump when the started lists arrive,
    // but still show the locations if only the started lists fail.
    const startedRequest = packingListsApi.listStarted().catch(() => {
      setStartedFailed(true);
      return [];
    });
    Promise.all([locationsApi.list(), startedRequest])
      .then(([loadedLocations, loadedStarted]) => {
        setLocations(loadedLocations);
        setStarted(loadedStarted);
      })
      .catch(() => setError("Klarte ikke å laste steder."));
  }, []);

  if (error) {
    return <div className="error-banner">{error}</div>;
  }

  if (locations === null) {
    return <p className="empty-state">Laster …</p>;
  }

  if (locations.length === 0) {
    return <p className="empty-state">Legg til et sted først under «Steder».</p>;
  }

  // Lists for a since-deleted location can't be opened, so leave them out.
  const startedLists = started.flatMap((trip) => {
    const location = locations.find((l) => l.id === trip.locationId);
    if (!location) return [];
    const items = trip.categories.flatMap((c) => c.items);
    return [{ trip, location, packed: items.filter((i) => i.checked).length, total: items.length }];
  });

  return (
    <div className="stack">
      <div>
        <div className="kicker">Planlegging</div>
        <h2>Pakkelister</h2>
      </div>

      {startedFailed && <div className="error-banner">Klarte ikke å laste påbegynte lister.</div>}

      {startedLists.length > 0 && (
        <section>
          <p className="category-title">Påbegynte lister</p>
          {startedLists.map(({ trip, location, packed, total }) => (
            <Link
              key={trip.id}
              to={`/packing-lists/${trip.locationId}/${trip.season}?trip=${trip.id}`}
              className="card card-link"
            >
              <p className="card-title">
                {location.name} · {SEASON_LABELS[trip.season]}
              </p>
              <p className="card-subtitle">
                {formatTripDate(trip.tripDate)} · {packed} av {total} pakket
              </p>
            </Link>
          ))}
        </section>
      )}

      {startedLists.length > 0 && <p className="category-title">Alle steder</p>}
      {locations.map((location) => (
        <div key={location.id} className="card">
          <p className="card-title">{location.name}</p>
          <div className="row season-row">
            {SEASONS.map((season) => (
              <Link
                key={season}
                to={`/packing-lists/${location.id}/${season}`}
                className="btn secondary"
                style={{ textDecoration: "none" }}
              >
                {SEASON_LABELS[season]}
              </Link>
            ))}
          </div>
        </div>
      ))}
    </div>
  );
}
