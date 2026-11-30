package com.stog.backend;

import com.uber.h3core.H3Core;
import com.uber.h3core.util.LatLng;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** RECORD-CELL-001: server-side H3 cells are always resolution 10 and cell ids round-trip only at that resolution. */
class RecordCellsTest {
    private final RecordCells cells = newCells();

    @Test
    void sameSpotMapsToOneResolutionTenCellAndDistantSpotsDiffer() throws Exception {
        long here = cells.cell(37.566500, 126.978000);
        assertEquals(here, cells.cell(37.566500, 126.978000));
        assertEquals(RecordCells.RESOLUTION, H3Core.newInstance().getResolution(here));
        assertNotEquals(here, cells.cell(37.576500, 126.978000));
    }

    @Test
    void centerFallsInsideItsOwnCellAndBoundaryIsAHexagon() {
        long cell = cells.cell(33.458000, 126.942000);
        LatLng center = cells.center(cell);
        assertEquals(cell, cells.cell(center.lat, center.lng));
        assertEquals(6, cells.boundary(cell).size());
    }

    @Test
    void cellIdRoundTripsAndOtherResolutionsOrGarbageAreRejected() throws Exception {
        long cell = cells.cell(35.179600, 129.075600);
        assertEquals(cell, cells.parse(cells.id(cell)));

        String coarser = H3Core.newInstance().latLngToCellAddress(35.179600, 129.075600, 9);
        for (String invalid : new String[] {coarser, "not-a-cell", "", "ffffffffffffffff"}) {
            RecordException rejected = assertThrows(RecordException.class, () -> cells.parse(invalid), invalid);
            assertEquals(400, rejected.status());
            assertEquals("INVALID_CELL", rejected.code());
        }
    }

    static RecordCells newCells() {
        try { return new RecordCells(); } catch (java.io.IOException exception) { throw new IllegalStateException(exception); }
    }
}
