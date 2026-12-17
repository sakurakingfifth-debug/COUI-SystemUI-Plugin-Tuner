package immo.controlcentre;

import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class GridPreferences {
    private final SharedPreferences preferences;
    private final Map<String, TileLayout.Span> sizes = new HashMap<>();
    private final Map<String, TileLayout.Position> positions = new HashMap<>();
    private final Set<String> manuallyPlaced = new HashSet<>();
    private final List<String> legacyOrder = new ArrayList<>();

    GridPreferences(SharedPreferences preferences) {
        this.preferences = preferences;
        try {
            JSONObject saved = new JSONObject(preferences.getString("layout", "{}"));
            JSONArray savedOrder = saved.optJSONArray("order");
            if (savedOrder != null) {
                for (int i = 0; i < savedOrder.length(); i++) legacyOrder.add(savedOrder.getString(i));
            }
            JSONObject savedSizes = saved.optJSONObject("sizes");
            if (savedSizes != null) {
                savedSizes.keys().forEachRemaining(id -> {
                    JSONArray size = savedSizes.optJSONArray(id);
                    if (size == null) return;
                    try {
                        sizes.put(id, new TileLayout.Span(size.optInt(0), size.optInt(1)));
                    } catch (IllegalArgumentException ignored) {
                        // A malformed size uses the tile's default.
                    }
                });
            }
            JSONObject savedPositions = saved.optJSONObject("positions");
            if (savedPositions != null) {
                savedPositions.keys().forEachRemaining(id -> {
                    JSONArray position = savedPositions.optJSONArray(id);
                    if (position != null) positions.put(id,
                            new TileLayout.Position(position.optInt(0, -1), position.optInt(1, -1)));
                });
            }
            JSONArray savedManual = saved.optJSONArray("manuallyPlaced");
            if (savedManual != null) {
                for (int i = 0; i < savedManual.length(); i++) manuallyPlaced.add(savedManual.getString(i));
            }
        } catch (JSONException ignored) {
            legacyOrder.clear();
        }
    }

    TileLayout.Span size(String id, TileLayout.Span fallback) {
        return sizes.getOrDefault(id, fallback);
    }

    TileLayout.Position position(String id) { return positions.get(id); }
    boolean manuallyPlaced(String id) { return manuallyPlaced.contains(id); }
    List<String> legacyOrder() { return legacyOrder; }

    void saveLayout(Map<String, TileLayout.Cell> layout, Set<String> manual) {
        Map<String, TileLayout.Span> newSizes = new HashMap<>(sizes);
        Map<String, TileLayout.Position> newPositions = new HashMap<>(positions);
        Set<String> newManual = new HashSet<>(manuallyPlaced);
        newManual.removeAll(layout.keySet());
        newManual.addAll(manual);
        layout.forEach((id, cell) -> {
            newSizes.put(id, cell.span());
            newPositions.put(id, cell.position());
        });
        if (legacyOrder.isEmpty() && sizes.equals(newSizes) && positions.equals(newPositions)
                && manuallyPlaced.equals(newManual)) return;

        JSONObject saved = new JSONObject();
        JSONObject savedSizes = new JSONObject();
        JSONObject savedPositions = new JSONObject();
        try {
            for (Map.Entry<String, TileLayout.Span> entry : newSizes.entrySet()) {
                TileLayout.Span span = entry.getValue();
                savedSizes.put(entry.getKey(), new JSONArray().put(span.columns()).put(span.rows()));
            }
            for (Map.Entry<String, TileLayout.Position> entry : newPositions.entrySet()) {
                TileLayout.Position position = entry.getValue();
                savedPositions.put(entry.getKey(), new JSONArray().put(position.column()).put(position.row()));
            }
            saved.put("sizes", savedSizes);
            saved.put("positions", savedPositions);
            saved.put("manuallyPlaced", new JSONArray(newManual));
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
        legacyOrder.clear();
        sizes.clear();
        sizes.putAll(newSizes);
        positions.clear();
        positions.putAll(newPositions);
        manuallyPlaced.clear();
        manuallyPlaced.addAll(newManual);
        preferences.edit().putString("layout", saved.toString()).apply();
    }
}
