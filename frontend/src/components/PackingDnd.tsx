import { useLayoutEffect, useRef, useState } from "react";
import type { ReactNode } from "react";
import {
  DndContext,
  DragOverlay,
  KeyboardSensor,
  MeasuringStrategy,
  PointerSensor,
  useDraggable,
  useDroppable,
  useSensor,
  useSensors,
} from "@dnd-kit/core";
import type { CollisionDetection, DragMoveEvent, Modifier } from "@dnd-kit/core";
import type { PackingCategory, PackingItem } from "../types";
import type { DropTarget } from "../utils/packing";
import { GripIcon } from "./Icons";

// itemId is null for the zones at the top and bottom of a category, and
// "section" is a whole category, which only other categories can be dropped on.
type DropData = { category: string; itemId: string | null; edge?: "start" | "end" | "section" };

const categoryDragId = (category: string) => `category:${category}`;

const isSection = (data: unknown) => (data as DropData | undefined)?.edge === "section";

/**
 * Categories only land between categories, and items only among items. Picks
 * the vertically closest one, and notes whether we're past its middle.
 *
 * Folding the items shifts the layout under a dragged category, so its
 * measured position can't be trusted; go by the pointer itself instead.
 */
const collisionDetection: CollisionDetection = (args) => {
  const { active, collisionRect, droppableContainers, droppableRects, pointerCoordinates } = args;
  const draggingCategory = active.data.current?.draggedCategory !== undefined;
  const y =
    draggingCategory && pointerCoordinates ? pointerCoordinates.y : collisionRect.top + collisionRect.height / 2;
  return droppableContainers
    .flatMap((droppableContainer) => {
      const rect = droppableRects.get(droppableContainer.id);
      if (!rect || isSection(droppableContainer.data.current) !== draggingCategory) return [];
      const distance = y - (rect.top + rect.height / 2);
      return [
        {
          id: droppableContainer.id,
          data: { droppableContainer, value: Math.abs(distance), pastMiddle: distance > 0 },
        },
      ];
    })
    .sort((a, b) => a.data.value - b.data.value);
};

/** What we're over right now. (The event's own `over` lags one move behind while dragging.) */
function closest({ collisions }: DragMoveEvent): { drop: DropData; pastMiddle: boolean } | null {
  const data = collisions?.[0]?.data;
  return data ? { drop: data.droppableContainer.data.current as DropData, pastMiddle: data.pastMiddle } : null;
}

/** Keeps a dragged category centred on the pointer when folding shifts the layout. */
const followPointer: Modifier = ({ active, activatorEvent, activeNodeRect, transform }) => {
  if (active?.data.current?.draggedCategory === undefined || !activeNodeRect) return transform;
  if (!(activatorEvent instanceof PointerEvent)) return transform;
  const offset = activatorEvent.clientY - (activeNodeRect.top + activeNodeRect.height / 2);
  return { ...transform, y: transform.y + offset };
};

/** The category to land before, null for last, or undefined when there is nowhere to land. */
function findCategoryTarget(e: DragMoveEvent, categories: PackingCategory[]): string | null | undefined {
  const over = closest(e);
  const index = categories.findIndex((c) => c.category === over?.drop.category);
  if (!over || index === -1) return undefined;
  return categories[index + (over.pastMiddle ? 1 : 0)]?.category ?? null;
}

function findTarget(e: DragMoveEvent, categories: PackingCategory[]): DropTarget | null {
  const over = closest(e);
  const items = categories.find((c) => c.category === over?.drop.category)?.items;
  if (!over || !items) return null;
  const data = over.drop;
  if (data.itemId === null) {
    return { category: data.category, beforeId: data.edge === "start" ? items[0]?.id ?? null : null };
  }
  const index = items.findIndex((i) => i.id === data.itemId) + (over.pastMiddle ? 1 : 0);
  return { category: data.category, beforeId: items[index]?.id ?? null };
}

/**
 * Drag and drop of items within and between categories, and of whole
 * categories. A line shows where the dragged thing will land. Items are folded
 * away while a category is dragged, so it only has to pass the headings.
 */
export function PackingDnd({
  categories,
  onMove,
  onMoveCategory,
  children,
}: {
  categories: PackingCategory[];
  onMove: (itemId: string, target: DropTarget) => void;
  onMoveCategory: (category: string, beforeCategory: string | null) => void;
  // beforeCategory: where a dragged category lands (null = last, undefined = none dragged).
  children: (target: DropTarget | null, beforeCategory: string | null | undefined) => ReactNode;
}) {
  const sensors = useSensors(useSensor(PointerSensor), useSensor(KeyboardSensor));
  const [dragged, setDragged] = useState<PackingItem | null>(null);
  const [target, setTarget] = useState<DropTarget | null>(null);
  const [draggedCategory, setDraggedCategory] = useState<string | null>(null);
  const [beforeCategory, setBeforeCategory] = useState<string | null | undefined>(undefined);
  const container = useRef<HTMLDivElement>(null);
  const scrollTo = useRef<string | null>(null);

  // Unfolding the items moves everything, so bring the category back into view.
  useLayoutEffect(() => {
    if (draggedCategory !== null || scrollTo.current === null) return;
    const wanted = scrollTo.current;
    scrollTo.current = null;
    [...(container.current?.children ?? [])]
      .find((el) => (el as HTMLElement).dataset.category === wanted)
      ?.scrollIntoView({ block: "center" });
  }, [draggedCategory]);

  const stop = () => {
    scrollTo.current = draggedCategory;
    setDragged(null);
    setTarget(null);
    setDraggedCategory(null);
    setBeforeCategory(undefined);
  };

  return (
    <DndContext
      sensors={sensors}
      collisionDetection={collisionDetection}
      // Folding the items away moves the drop zones after the drag has started.
      measuring={{ droppable: { strategy: MeasuringStrategy.Always } }}
      accessibility={{
        screenReaderInstructions: {
          draggable: "Trykk mellomrom for å løfte, piltastene for å flytte, mellomrom for å slippe og Escape for å avbryte.",
        },
        announcements: {
          onDragStart: () => "Løftet.",
          onDragOver: ({ over }) => (over ? `Over ${(over.data.current as DropData).category}.` : undefined),
          onDragEnd: () => "Sluppet.",
          onDragCancel: () => "Avbrutt.",
        },
      }}
      onDragStart={({ active }) => {
        setDraggedCategory(active.data.current?.draggedCategory ?? null);
        setDragged(categories.flatMap((c) => c.items).find((i) => i.id === active.id) ?? null);
      }}
      onDragMove={(e) => {
        if (draggedCategory !== null) {
          setBeforeCategory(findCategoryTarget(e, categories));
          return;
        }
        const next = findTarget(e, categories);
        setTarget((prev) =>
          prev?.category === next?.category && prev?.beforeId === next?.beforeId ? prev : next
        );
      }}
      onDragCancel={stop}
      onDragEnd={(e) => {
        if (draggedCategory !== null) {
          const before = findCategoryTarget(e, categories);
          stop();
          if (before !== undefined) onMoveCategory(draggedCategory, before);
          return;
        }
        const final = findTarget(e, categories);
        stop();
        if (final) onMove(String(e.active.id), final);
      }}
    >
      <div ref={container} className={draggedCategory !== null ? "folded" : undefined}>
        {children(target, beforeCategory)}
      </div>
      <DragOverlay dropAnimation={null} modifiers={[followPointer]}>
        {dragged && (
          <div className="item-card item-card-dragged">
            <span className="item-card-name">{dragged.name}</span>
            <GripIcon />
          </div>
        )}
        {draggedCategory !== null && (
          <div className="item-card item-card-dragged">
            <span className="item-card-name category-title">{draggedCategory}</span>
            <GripIcon />
          </div>
        )}
      </DragOverlay>
    </DndContext>
  );
}

export function PackingItemCard({
  item,
  category,
  dropBefore,
  readOnly,
  children,
}: {
  item: PackingItem;
  category: string;
  dropBefore: boolean;
  readOnly: boolean;
  children: ReactNode;
}) {
  const id = item.id ?? `${category}/${item.name}`;
  const disabled = readOnly || !item.id;
  const { setNodeRef: setDragRef, setActivatorNodeRef, attributes, listeners, isDragging } = useDraggable({ id, disabled });
  const { setNodeRef: setDropRef } = useDroppable({ id, disabled, data: { category, itemId: id } satisfies DropData });

  return (
    <li
      ref={(node) => {
        setDragRef(node);
        setDropRef(node);
      }}
      className={`item-card ${item.checked ? "checked" : ""} ${isDragging ? "dragging" : ""} ${dropBefore ? "drop-line" : ""}`}
    >
      {children}
      {!disabled && (
        <button
          ref={setActivatorNodeRef}
          type="button"
          className="icon-btn drag-handle"
          {...attributes}
          {...listeners}
          aria-label={`Flytt ${item.name}`}
        >
          <GripIcon />
        </button>
      )}
    </li>
  );
}

export function CategorySection({
  category,
  dropBefore,
  dropAfter,
  children,
}: {
  category: string;
  dropBefore: boolean;
  dropAfter: boolean;
  children: ReactNode;
}) {
  const { setNodeRef } = useDroppable({
    id: `section:${category}`,
    data: { category, itemId: null, edge: "section" } satisfies DropData,
  });
  return (
    <div
      ref={setNodeRef}
      data-category={category}
      className={`category-section ${dropBefore ? "drop-line" : ""} ${dropAfter ? "drop-line-after" : ""}`}
    >
      {children}
    </div>
  );
}

/** The heading row: drag it by its handle to move the category, or drop an item on it to put the item first. */
export function CategoryHeading({
  category,
  readOnly,
  children,
}: {
  category: string;
  readOnly: boolean;
  children: ReactNode;
}) {
  const { setNodeRef: setDropRef } = useDroppable({
    id: `start:${category}`,
    data: { category, itemId: null, edge: "start" } satisfies DropData,
  });
  const { setNodeRef: setDragRef, setActivatorNodeRef, attributes, listeners, isDragging } = useDraggable({
    id: categoryDragId(category),
    disabled: readOnly,
    data: { draggedCategory: category },
  });
  return (
    <div
      ref={(node) => {
        setDropRef(node);
        setDragRef(node);
      }}
      className={`row-between category-heading ${isDragging ? "dragging" : ""}`}
    >
      {children}
      {!readOnly && (
        <button
          ref={setActivatorNodeRef}
          type="button"
          className="icon-btn drag-handle"
          {...attributes}
          {...listeners}
          aria-label={`Flytt kategorien ${category}`}
        >
          <GripIcon />
        </button>
      )}
    </div>
  );
}

/** Makes the bottom of a category a drop zone, so empty categories work too. */
export function CategoryEnd({
  category,
  dropHere,
  children,
}: {
  category: string;
  dropHere: boolean;
  children: ReactNode;
}) {
  const { setNodeRef } = useDroppable({
    id: `end:${category}`,
    data: { category, itemId: null, edge: "end" } satisfies DropData,
  });
  return (
    <div ref={setNodeRef} className={`category-edge ${dropHere ? "drop-line" : ""}`}>
      {children}
    </div>
  );
}
