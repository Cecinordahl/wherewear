export function formatTripDate(tripDate: string | null): string {
  if (!tripDate) return "Uten dato";
  return new Date(`${tripDate}T00:00`).toLocaleDateString("nb-NO", {
    day: "numeric",
    month: "short",
    year: "numeric",
  });
}
