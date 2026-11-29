package com.stog.backend;

import java.io.IOException;
import java.util.List;

import com.uber.h3core.H3Core;
import com.uber.h3core.util.LatLng;
import org.springframework.stereotype.Component;

/** H3 cells for records. Resolution 10 is the specification's starting value; stored cells never change resolution with zoom. */
@Component
final class RecordCells {
    static final int RESOLUTION = 10;
    private final H3Core h3;

    RecordCells() throws IOException { this.h3 = H3Core.newInstance(); }

    long cell(double latitude, double longitude) { return h3.latLngToCell(latitude, longitude, RESOLUTION); }
    LatLng center(long cell) { return h3.cellToLatLng(cell); }
    List<LatLng> boundary(long cell) { return h3.cellToBoundary(cell); }
    String id(long cell) { return h3.h3ToString(cell); }

    long parse(String id) {
        try {
            long cell = h3.stringToH3(id);
            if (!h3.isValidCell(cell) || h3.getResolution(cell) != RESOLUTION) throw new IllegalArgumentException();
            return cell;
        } catch (RuntimeException exception) {
            throw new RecordException(400, "INVALID_CELL", "The cell is invalid");
        }
    }
}
