package com.wherewear.backend.model;

import java.util.UUID;

public class PackingItem {

    // Stable id so single items can be edited/removed (e.g. via MCP). Items
    // stored before ids existed get one assigned the next time they're read.
    private String id;

    private String name;
    private boolean checked;

    // Optional, e.g. 3 pairs of socks; null = not specified.
    private Integer quantity;

    // Optional free text, e.g. "den blå".
    private String note;

    // Link to an inventory item: set when auto-matched at generation time,
    // or when an item is added with an explicit item_id via MCP.
    private String sourceInventoryItemId;

    public PackingItem() {
    }

    public PackingItem(String name, boolean checked, String sourceInventoryItemId) {
        this(newId(), name, checked, null, null, sourceInventoryItemId);
    }

    public PackingItem(String id, String name, boolean checked, Integer quantity, String note, String sourceInventoryItemId) {
        this.id = id;
        this.name = name;
        this.checked = checked;
        this.quantity = quantity;
        this.note = note;
        this.sourceInventoryItemId = sourceInventoryItemId;
    }

    public static String newId() {
        return UUID.randomUUID().toString();
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public boolean isChecked() {
        return checked;
    }

    public void setChecked(boolean checked) {
        this.checked = checked;
    }

    public Integer getQuantity() {
        return quantity;
    }

    public void setQuantity(Integer quantity) {
        this.quantity = quantity;
    }

    public String getNote() {
        return note;
    }

    public void setNote(String note) {
        this.note = note;
    }

    public String getSourceInventoryItemId() {
        return sourceInventoryItemId;
    }

    public void setSourceInventoryItemId(String sourceInventoryItemId) {
        this.sourceInventoryItemId = sourceInventoryItemId;
    }
}
