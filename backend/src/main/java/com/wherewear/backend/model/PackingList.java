package com.wherewear.backend.model;

import com.google.cloud.firestore.annotation.DocumentId;
import com.google.cloud.firestore.annotation.ServerTimestamp;

import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The default list for a location+season: the union of every category and
 * item ever added to a trip there (see PackingTrip), so new trips start
 * complete and only need trimming. Item checked state here is unused.
 */
public class PackingList {

    // Deterministic: {userId}_{locationId}_{season}
    @DocumentId
    private String id;

    private String userId;
    private String locationId;
    private Season season;
    private List<PackingCategory> categories = new ArrayList<>();

    // Category -> names of items the user has moved to another category, so
    // templates and older trips don't bring them back in the old one.
    private Map<String, List<String>> movedOut = new HashMap<>();

    @ServerTimestamp
    private Date generatedAt;

    @ServerTimestamp
    private Date updatedAt;

    public PackingList() {
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }

    public String getLocationId() {
        return locationId;
    }

    public void setLocationId(String locationId) {
        this.locationId = locationId;
    }

    public Season getSeason() {
        return season;
    }

    public void setSeason(Season season) {
        this.season = season;
    }

    public List<PackingCategory> getCategories() {
        return categories;
    }

    public void setCategories(List<PackingCategory> categories) {
        this.categories = categories;
    }

    public Map<String, List<String>> getMovedOut() {
        return movedOut;
    }

    public void setMovedOut(Map<String, List<String>> movedOut) {
        this.movedOut = movedOut;
    }

    public Date getGeneratedAt() {
        return generatedAt;
    }

    public void setGeneratedAt(Date generatedAt) {
        this.generatedAt = generatedAt;
    }

    public Date getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Date updatedAt) {
        this.updatedAt = updatedAt;
    }
}
