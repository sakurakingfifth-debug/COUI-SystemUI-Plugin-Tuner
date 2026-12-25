package immo.controlcentre;

import android.graphics.drawable.Drawable;
import android.view.View;
import java.util.List;
import java.util.function.Consumer;

interface TileSource {
    record State(CharSequence label, CharSequence status, Drawable icon, String glyph,
                 int tint, int state, boolean secondary, boolean longClick) {}

    String id();
    default TileLayout.Span defaultSize() { return TileLayout.Span.SMALL; }
    default TileLayout.Span allowedSize(TileLayout.Span proposed) {
        return proposed.columns() <= 2 ? proposed : new TileLayout.Span(2, proposed.rows());
    }
    /** Optional content-driven preferred span (for example a row that fits its visible cards). */
    default TileLayout.Span preferredSize(TileLayout.Span current) { return current; }
    default List<TileLayout.Span> resizeSizes() { return TileLayout.SIZES.subList(0, 4); }
    void start(Consumer<State> observer);
    void stop();
    default View createView(TileLayout.Span span) { return null; }
    default void updateView(View view) {}
    default void releaseView(View view) {}
    default boolean nativeTouch(TileLayout.Span span) { return false; }
    default boolean reuseViewOnResize() { return false; }
    default void resizeView(View view, TileLayout.Span span) {}
    default void updateShape(View view, float widthProgress) {}
    default View resizeContent(View view) { return null; }
    default void click(View view) {}
    default void longClick(View view) {}
    default void secondaryClick(View view) {}
    default boolean removable() { return true; }
}
