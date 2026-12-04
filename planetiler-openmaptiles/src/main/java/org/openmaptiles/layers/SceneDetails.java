package org.openmaptiles.layers;

import com.onthegomap.planetiler.FeatureCollector;
import com.onthegomap.planetiler.reader.SourceFeature;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What osmDrive needs at zoom 14 beyond OpenMapTiles' own attributes, so that its kart game and flyover
 * (and myTracks Neo, which takes them in) read the world from these tiles instead of a tile set of
 * their own: the layers {@code road_point} and {@code tree}, and the parsing of lengths and counts the
 * building and transportation layers' additions share. The values follow the former {@code drive}
 * tile set's, which tilemaker built and these layers replace.
 */
final class SceneDetails {

  private SceneDetails() {}

  static final String ROAD_POINT_LAYER = "road_point";
  static final String TREE_LAYER = "tree";
  private static final int BUFFER_SIZE = 4;

  /** The road points osmDrive draws: zebra stripes at crossings, traffic lights at signals. */
  private static final Map<String, String> POINT_KINDS = Map.of(
    "traffic_signals", "signals",
    "crossing", "crossing"
  );

  /**
   * Where a road ({@code railway=level_crossing}) or a path ({@code railway=crossing}) crosses a
   * railway: osmDrive draws its barriers and lights. A railway's tag comes first, since a path's
   * crossing of a railway often carries {@code highway=crossing} too.
   */
  private static final Map<String, String> RAIL_CROSSING_KINDS = Map.of(
    "level_crossing", "level_crossing",
    "crossing", "rail_crossing"
  );

  private static final Set<String> LEAF_TYPES = Set.of("broadleaved", "needleleaved", "mixed", "leafless");

  /** A building passage or a roofed way: buildings open for it, it is no tunnel. */
  private static final Set<String> COVERED = Set.of("yes", "arcade", "colonnade");

  private static final Pattern NUMBER_AND_UNIT = Pattern.compile("^\\s*(\\d+[.,]?\\d*)\\s*(.*?)\\s*$");
  private static final Pattern FEET = Pattern.compile("^\\s*(\\d+\\.?\\d*)\\s*'");

  /** A length in meters rounded to 0.1 m, from meters or feet, or null if it cannot be read. */
  static Double meters(Object tag) {
    if (!(tag instanceof String value) || value.isBlank()) {
      return null;
    }
    double number;
    String unit;
    Matcher feet = FEET.matcher(value);
    if (feet.find()) {
      number = Double.parseDouble(feet.group(1));
      unit = "ft";
    } else {
      Matcher matcher = NUMBER_AND_UNIT.matcher(value);
      if (!matcher.matches()) {
        return null;
      }
      number = Double.parseDouble(matcher.group(1).replace(',', '.'));
      unit = matcher.group(2).toLowerCase(Locale.ROOT);
    }
    switch (unit) {
      case "", "m", "meter", "metre", "meters", "metres" -> {
      }
      case "ft", "feet", "foot" -> number *= 0.3048;
      default -> {
        return null;
      }
    }
    return Math.round(number * 10) / 10.0;
  }

  /** A plain number such as a count of lanes or levels, or null. */
  static Double plainNumber(Object tag) {
    if (!(tag instanceof String value) || value.isBlank()) {
      return null;
    }
    Matcher matcher = NUMBER_AND_UNIT.matcher(value);
    if (!matcher.matches() || !matcher.group(2).isEmpty()) {
      return null;
    }
    return Double.parseDouble(matcher.group(1).replace(',', '.'));
  }

  /** A whole positive count, such as of lanes, or null. */
  static Integer count(Object tag) {
    Double number = plainNumber(tag);
    return number != null && number >= 1 && number == Math.floor(number) ? number.intValue() : null;
  }

  static String text(Object tag) {
    return tag instanceof String value && !value.isBlank() ? value : null;
  }

  /** The sixteen compass points, in order from north clockwise, 22.5 degrees apart. */
  private static final java.util.List<String> COMPASS_POINTS = java.util.List.of(
    "N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE", "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW"
  );

  /**
   * A direction in degrees from north clockwise, from 0 up to 360, rounded to a whole degree:
   * a number of degrees, or one of the sixteen compass points ({@code roof:direction} is mapped
   * both ways); null for anything else.
   */
  static Integer degrees(Object tag) {
    if (!(tag instanceof String value) || value.isBlank()) {
      return null;
    }
    int point = COMPASS_POINTS.indexOf(value.trim().toUpperCase(Locale.ROOT));
    if (point >= 0) {
      return (int) Math.round(point * 22.5) % 360;
    }
    Double number = plainNumber(value);
    if (number == null) {
      return null;
    }
    return (int) (Math.round(number) % 360);
  }

  /** The tag's value if it is one of the given ones, else null. */
  static String oneOf(Object tag, Set<String> values) {
    return tag instanceof String value && values.contains(value) ? value : null;
  }

  /** Whether a highway is a building passage or covered, which OpenMapTiles' brunnel calls a tunnel. */
  static boolean isPassage(SourceFeature feature) {
    String covered = feature.getString("covered");
    return "building_passage".equals(feature.getString("tunnel")) || (covered != null && COVERED.contains(covered));
  }

  /**
   * The road points and trees, from every OSM element: a node tagged as traffic signals or a
   * crossing becomes a point of {@code road_point} with its {@code kind} (and a crossing's
   * {@code crossing}), a crossing of a railway one of kind {@code level_crossing} (a road's) or
   * {@code rail_crossing} (a path's) with its {@code barrier} and {@code light}; a tree ({@code natural=tree}) a point and a row of trees
   * ({@code natural=tree_row}) a line of {@code tree}, with {@code leaf_type}, {@code genus} and
   * {@code height} and {@code crown} (the crown's diameter) in meters. Zoom 14 only.
   */
  static void process(SourceFeature feature, FeatureCollector features) {
    String natural = feature.getString("natural");
    if ("tree".equals(natural) && feature.isPoint()) {
      tree(feature, features.point(TREE_LAYER));
      return;
    }
    if ("tree_row".equals(natural) && feature.canBeLine()) {
      tree(feature, features.line(TREE_LAYER));
      return;
    }
    if (!feature.isPoint()) {
      return;
    }
    // Map.of and Set.of refuse null keys: most elements have no railway and no highway.
    String railway = feature.getString("railway");
    String railCrossing = railway != null ? RAIL_CROSSING_KINDS.get(railway) : null;
    if (railCrossing != null) {
      features.point(ROAD_POINT_LAYER)
        .setBufferPixels(BUFFER_SIZE)
        .setMinZoom(14)
        .setAttr("kind", railCrossing)
        .setAttr("barrier", text(feature.getString("crossing:barrier")))
        .setAttr("light", text(feature.getString("crossing:light")));
      return;
    }
    String highway = feature.getString("highway");
    String kind = highway != null ? POINT_KINDS.get(highway) : null;
    if (kind == null) {
      return;
    }
    var point = features.point(ROAD_POINT_LAYER)
      .setBufferPixels(BUFFER_SIZE)
      .setMinZoom(14)
      .setAttr("kind", kind);
    if ("crossing".equals(kind)) {
      point.setAttr("crossing", text(feature.getString("crossing")));
    }
  }

  private static void tree(SourceFeature feature, FeatureCollector.Feature tree) {
    String leafType = feature.getString("leaf_type");
    tree.setBufferPixels(BUFFER_SIZE)
      .setMinZoom(14)
      .setAttr("leaf_type", leafType != null && LEAF_TYPES.contains(leafType) ? leafType : null)
      .setAttr("genus", text(feature.getString("genus")))
      .setAttr("height", meters(feature.getString("height")))
      .setAttr("crown", meters(feature.getString("diameter_crown")));
  }
}
