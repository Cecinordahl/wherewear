import type { PackingCategory } from "../types";

// Where a dragged item lands: before another item, or last in the category.
export interface DropTarget {
  category: string;
  beforeId: string | null;
}

/** Moves a category to just before another one, or last if beforeCategory is null. */
export function moveCategory(
  categories: PackingCategory[],
  category: string,
  beforeCategory: string | null
): PackingCategory[] {
  const moved = categories.find((c) => c.category === category);
  if (!moved || beforeCategory === category) return categories;
  const rest = categories.filter((c) => c !== moved);
  const index = rest.findIndex((c) => c.category === beforeCategory);
  rest.splice(index === -1 ? rest.length : index, 0, moved);
  return rest;
}

export function moveItem(categories: PackingCategory[], itemId: string, target: DropTarget): PackingCategory[] {
  const item = categories.flatMap((c) => c.items).find((i) => i.id === itemId);
  if (!item || target.beforeId === itemId) return categories;
  return categories.map((c) => {
    const items = c.items.filter((i) => i.id !== itemId);
    if (c.category === target.category) {
      const index = items.findIndex((i) => i.id === target.beforeId);
      items.splice(index === -1 ? items.length : index, 0, item);
    }
    return { ...c, items };
  });
}
