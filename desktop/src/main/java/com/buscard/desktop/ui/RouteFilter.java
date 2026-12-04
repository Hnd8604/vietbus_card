package com.buscard.desktop.ui;

import com.buscard.desktop.net.Api.Route;
import java.util.List;
import javax.swing.JComboBox;

/** "Tất cả tuyến" hoặc một tuyến. */
final class RouteFilter extends JComboBox<Object> {

    RouteFilter() {
        addItem("Mọi tuyến");
        setMaximumRowCount(15);
    }

    void showRoutes(List<Route> routes) {
        Integer selected = selectedId();
        removeAllItems();
        addItem("Mọi tuyến");
        for (Route r : routes) {
            addItem(r);
            if (selected != null && selected == r.routeId()) {
                setSelectedItem(r);
            }
        }
    }

    Integer selectedId() {
        return getSelectedItem() instanceof Route r ? Integer.valueOf(r.routeId()) : null;
    }
}
