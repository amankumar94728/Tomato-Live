package com.tomato.live.common;

public final class Geo {
    private static final double EARTH_METERS = 6_371_000;
    private Geo() {}

    public record Point(double lat, double lng) {}

    public static double meters(Point a, Point b) {
        double dLat = Math.toRadians(b.lat() - a.lat());
        double dLng = Math.toRadians(b.lng() - a.lng());
        double h = Math.pow(Math.sin(dLat / 2), 2)
                + Math.cos(Math.toRadians(a.lat())) * Math.cos(Math.toRadians(b.lat())) * Math.pow(Math.sin(dLng / 2), 2);
        return 2 * EARTH_METERS * Math.asin(Math.min(1, Math.sqrt(h)));
    }
}
