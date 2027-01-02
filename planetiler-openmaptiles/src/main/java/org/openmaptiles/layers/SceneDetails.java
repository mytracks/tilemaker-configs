package org.openmaptiles.layers;

import static org.openmaptiles.util.Utils.coalesce;

import com.onthegomap.planetiler.FeatureCollector;
import com.onthegomap.planetiler.geo.GeoUtils;
import com.onthegomap.planetiler.geo.GeometryException;
import com.onthegomap.planetiler.reader.SourceFeature;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.locationtech.jts.algorithm.MinimumDiameter;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.Polygon;
import org.openmaptiles.generated.OpenMapTilesSchema;

/**
 * What osmDrive needs at zoom 14 beyond OpenMapTiles' own attributes, so that its kart game and flyover
 * (and myTracks Neo, which takes them in) read the world from these tiles instead of a tile set of
 * their own: the layers {@code road_point} and {@code tree}, and the parsing of lengths and counts the
 * building and transportation layers' additions share. The values follow the former {@code drive}
 * tile set's, which tilemaker built and these layers replace.
 * <p>
 * And what myTracks Neo needs to draw lighthouses: the marks every lighthouse of the
 * {@code building} layer carries, and the lighthouses mapped without a building, which the
 * building layer's own mapping does not see.
 * <p>
 * And what it needs of bridges: how they are built, which the transportation layer's bridges carry,
 * and the layer {@code bridge_point} of their supports and their clearance over the water.
 * <p>
 * And the structures one sees from far away: the layer {@code landmark_point} of wind turbines,
 * chimneys, cooling towers, water towers, communications towers, masts, observation towers and
 * windmills; and of the small ones of the countryside that are mapped without a building.
 * <p>
 * And the cranes of ports and works with the rails they travel on: the layer {@code crane}.
 * <p>
 * And the overhead power lines with their pylons and substations, the layer {@code power_line}, and what
 * tells the ships that lie moored for good apart.
 * <p>
 * And the areas of campsites, the layer {@code campsite}, on which it stands tents and caravans.
 */
final class SceneDetails {

  private SceneDetails() {}

  static final String ROAD_POINT_LAYER = "road_point";
  static final String TREE_LAYER = "tree";
  static final String BRIDGE_POINT_LAYER = "bridge_point";
  static final String LANDMARK_POINT_LAYER = "landmark_point";
  static final String CRANE_LAYER = "crane";
  static final String POWER_LINE_LAYER = "power_line";
  static final String CAMPSITE_LAYER = "campsite";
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

  /** The values of seamark:landmark:colour_pattern, the scheme's own list. */
  private static final Set<String> MARK_PATTERNS = Set.of(
    "horizontal", "vertical", "diagonal", "squared", "stripes", "border", "cross", "saltire"
  );

  /** A building passage or a roofed way: buildings open for it, it is no tunnel. */
  private static final Set<String> COVERED = Set.of("yes", "arcade", "colonnade");

  /**
   * The structures of bridges written, by the values of {@code bridge:structure} and of the older
   * {@code bridge}; {@code beam} is apart, see {@link #bridgeStructure}.
   */
  private static final Map<String, String> BRIDGE_STRUCTURES = Map.of(
    "suspension", "suspension",
    "suspension_bridge", "suspension",
    "cable-stayed", "cable-stayed",
    "arch", "arch",
    "truss", "truss",
    "humpback", "humpback"
  );

  private static final Set<String> BRIDGE_KINDS = Set.of("covered", "viaduct", "aqueduct");

  /** What bridges are made of, as few values as a drawing tells apart. */
  private static final Map<String, String> BRIDGE_MATERIALS = Map.ofEntries(
    Map.entry("stone", "stone"),
    Map.entry("sandstone", "stone"),
    Map.entry("limestone", "stone"),
    Map.entry("granite", "stone"),
    Map.entry("marble", "stone"),
    Map.entry("brick", "brick"),
    Map.entry("concrete", "concrete"),
    Map.entry("reinforced_concrete", "concrete"),
    Map.entry("metal", "metal"),
    Map.entry("steel", "metal"),
    Map.entry("iron", "metal"),
    Map.entry("cast_iron", "metal"),
    Map.entry("wrought_iron", "metal"),
    Map.entry("wood", "wood")
  );

  /** The supports of bridges written; abutments are the banks, and {@code yes} says nothing. */
  private static final Map<String, String> BRIDGE_SUPPORTS = Map.of(
    "pylon", "pylon",
    "pier", "pier",
    "pillar", "pier",
    "lift_pier", "pier",
    "pivot_pier", "pier"
  );

  private static final String WIND_TURBINE = "wind_turbine";
  private static final String CHIMNEY = "chimney";
  private static final String COOLING_TOWER = "cooling_tower";
  private static final String WATER_TOWER = "water_tower";
  private static final String COMMUNICATIONS_TOWER = "communications_tower";
  private static final String MAST = "mast";
  private static final String OBSERVATION_TOWER = "observation_tower";
  private static final String WINDMILL = "windmill";

  /** The values of {@code man_made}, {@code building} and {@code building:part} that name a landmark. */
  private static final Set<String> LANDMARK_VALUES = Set.of(
    CHIMNEY, COOLING_TOWER, WATER_TOWER, COMMUNICATIONS_TOWER, WINDMILL
  );

  /**
   * The landmarks myTracks Neo draws from a model of their own at zoom 13 too: a building that is
   * one of them carries no height there (see {@link Building}), or a block stood round the model.
   */
  private static final Set<String> MODELLED_LANDMARKS = Set.of(WIND_TURBINE, CHIMNEY, COOLING_TOWER);

  /** How a tower or mast is built, by the values of {@code tower:construction}. */
  private static final Map<String, String> CONSTRUCTIONS = Map.of(
    "lattice", "lattice",
    "lattice_steel", "lattice",
    "freestanding", "freestanding",
    "guyed_lattice", "guyed_lattice",
    "guyed_tube", "guyed_tube",
    "monopole", "monopole",
    "concrete", "concrete",
    "concealed", "concealed"
  );

  /** The values of {@code tower:construction} that say what a tower is made of instead. */
  private static final Map<String, String> CONSTRUCTION_MATERIALS = Map.of(
    "wood", "wood",
    "stone", "stone",
    "brick", "brick",
    "steel", "steel"
  );

  /** The landmarks that carry how they are built. */
  private static final Set<String> CONSTRUCTED = Set.of(COMMUNICATIONS_TOWER, MAST, OBSERVATION_TOWER);

  /**
   * How a windmill is built, by the values of {@code windmill:type}, which is mapped in words of several
   * languages: a mill whose body turns on a post, one of eight sides whose cap turns, or a round
   * tower. A {@code tjasker} is a small screw on a slanting pole. Names that say only where a mill
   * stands or how high (a Dutch {@code stellingmolen}) are left out: its outline tells more.
   */
  private static final Map<String, String> MILL_TYPES = Map.ofEntries(
    Map.entry("post", "post"),
    Map.entry("post_mill", "post"),
    Map.entry("standerdmolen", "post"),
    Map.entry("standaardmolen", "post"),
    Map.entry("wipmolen", "post"),
    Map.entry("spinnenkop", "post"),
    Map.entry("paltrok", "post"),
    Map.entry("paltrockwindmühle", "post"),
    Map.entry("bockwindmühle", "post"),
    Map.entry("smock", "smock"),
    Map.entry("smock_mill", "smock"),
    Map.entry("tower", "tower"),
    Map.entry("tower_mill", "tower"),
    Map.entry("turmholländer", "tower"),
    Map.entry("de:turmholländer", "tower"),
    Map.entry("turmholländermühle", "tower"),
    Map.entry("tjasker", "tjasker")
  );

  /** An outline longer than this times its width is no mill's alone, but one with its house. */
  private static final double MILL_LONGEST = 1.2;
  /** A corner of an outline turns by more than this, in radians; less is a point along a wall. */
  private static final double CORNER_TURN = Math.toRadians(12);
  /** From this share of a circle's area for the same rim on, an outline of many corners is round. */
  private static final double ROUNDNESS = 0.88;

  /** The kinds of cranes, by the values of {@code crane:type}. */
  private static final Map<String, String> CRANE_TYPES = Map.ofEntries(
    Map.entry("gantry_crane", "gantry"),
    Map.entry("gantry", "gantry"),
    Map.entry("rail_mounted_gantry", "gantry"),
    Map.entry("rail_mounted_gantry_crane", "gantry"),
    Map.entry("portal_crane", "portal"),
    Map.entry("portal", "portal"),
    Map.entry("luffing jib crane", "portal"),
    Map.entry("floor-mounted_crane", "floor"),
    Map.entry("tower_crane", "tower"),
    Map.entry("travel_lift", "lift")
  );

  /** What a crane is for, by the seamarks' list. */
  private static final Set<String> CRANE_CATEGORIES = Set.of("container", "travelling", "sheerlegs", "a-frame");

  /** The cranes that may be seen from far away, which are written at zoom 13 too. */
  private static final Set<String> TALL_CRANES = Set.of("gantry", "portal");

  /**
   * How a pylon carries its conductors, by the values of {@code design}. More than the app has models for,
   * so that another model needs no build of the planet; a value with its count of levels or its guys is
   * taken to the shape alone.
   */
  private static final Map<String, String> PYLON_DESIGNS = Map.ofEntries(
    Map.entry("donau", "donau"),
    Map.entry("donau_inverse", "donau_inverse"),
    Map.entry("one-level", "one-level"),
    Map.entry("semi-horizontal_one-level", "one-level"),
    Map.entry("two-level", "two-level"),
    Map.entry("three-level", "three-level"),
    Map.entry("four-level", "four-level"),
    Map.entry("six-level", "six-level"),
    Map.entry("barrel", "barrel"),
    Map.entry("portal", "portal"),
    Map.entry("portal_two-level", "portal"),
    Map.entry("portal_three-level", "portal"),
    Map.entry("h-frame", "h-frame"),
    Map.entry("guyed_h-frame", "h-frame"),
    Map.entry("h-frame_one-level", "h-frame"),
    Map.entry("h-frame_two-level", "h-frame"),
    Map.entry("h-frame_three-level", "h-frame"),
    Map.entry("guyed_v-frame", "v-frame"),
    Map.entry("guyed-v", "v-frame"),
    Map.entry("y-frame", "y-frame"),
    Map.entry("delta", "delta"),
    Map.entry("delta_two-level", "delta"),
    Map.entry("bipole", "bipole"),
    Map.entry("triangle", "triangle"),
    Map.entry("armless_triangle", "triangle"),
    Map.entry("asymmetric", "asymmetric"),
    Map.entry("armless_asymmetric", "asymmetric"),
    Map.entry("flag", "flag"),
    Map.entry("armless_flag", "flag"),
    Map.entry("monopolar", "monopolar"),
    Map.entry("guyed_monopolar", "monopolar")
  );

  /** What a pylon is built as, by {@code structure}; most are lattice, which goes without saying. */
  private static final Map<String, String> PYLON_STRUCTURES = Map.of("tubular", "tubular", "solid", "solid");

  /** Where what carries power is not to be seen from outside, by the values of {@code location}. */
  private static final Set<String> HIDDEN_LOCATIONS = Set.of("underground", "indoor", "underwater", "kiosk");

  /** The transformers that are no large box on a substation's ground: on poles, or instruments in a bay. */
  private static final Set<String> SMALL_TRANSFORMERS = Set.of(
    "distribution", "minor_distribution", "current", "potential", "booster", "no"
  );

  /**
   * A substation that does not say of which kind it is, is a ground from this area on, in square meters; most
   * smaller ones are huts at a street, which {@link #smallStructure} writes.
   */
  private static final double SUBSTATION_GROUND = 100;

  /** A voltage above this, in kilovolts, is a mistake: the highest line has 1,150. */
  private static final double HIGHEST_VOLTAGE = 2_000;

  /**
   * The kinds of ships, by the values of {@code ship:type}, with spaces written as {@code _}. A
   * {@code warship} has no model in the app yet and is built by its length.
   */
  private static final Map<String, String> SHIP_TYPES = Map.ofEntries(
    Map.entry("submarine", "submarine"),
    Map.entry("semi_submarine", "submarine"),
    Map.entry("tug", "tug"),
    Map.entry("tugboat", "tug"),
    Map.entry("steam_tug", "tug"),
    Map.entry("icebreaker", "tug"),
    Map.entry("lifeboat", "tug"),
    Map.entry("fireboat", "tug"),
    Map.entry("patrol_boat", "tug"),
    Map.entry("police_boat", "tug"),
    Map.entry("pilot_boat", "tug"),
    Map.entry("harbour_service", "tug"),
    Map.entry("buoy_tender", "tug"),
    Map.entry("lighthouse_tender", "tug"),
    Map.entry("fishing_boat", "tug"),
    Map.entry("fishing_trawler", "tug"),
    Map.entry("trawler", "tug"),
    Map.entry("cutter", "tug"),
    Map.entry("cargo", "cargo"),
    Map.entry("cargo_ship", "cargo"),
    Map.entry("cargo_riverboat", "cargo"),
    Map.entry("freighter", "cargo"),
    Map.entry("tanker", "cargo"),
    Map.entry("liberty_ship", "cargo"),
    Map.entry("passenger", "passenger"),
    Map.entry("passenger_ship", "passenger"),
    Map.entry("ferry", "passenger"),
    Map.entry("ocean_liner", "passenger"),
    Map.entry("cruise_ship", "passenger"),
    Map.entry("river_cruiser", "passenger"),
    Map.entry("riverboat", "passenger"),
    Map.entry("paddle_steamer", "passenger"),
    Map.entry("stern_wheeler", "passenger"),
    Map.entry("excursion_boat", "passenger"),
    Map.entry("lightship", "lightship"),
    Map.entry("light_vessel", "lightship"),
    Map.entry("sailing_ship", "sailing"),
    Map.entry("sailship", "sailing"),
    Map.entry("sailboat", "sailing"),
    Map.entry("steel_sailing_vessel", "sailing"),
    Map.entry("full_rigged_ship", "sailing"),
    Map.entry("schooner", "sailing"),
    Map.entry("bark", "sailing"),
    Map.entry("barque", "sailing"),
    Map.entry("brig", "sailing"),
    Map.entry("galleon", "sailing"),
    Map.entry("tjalk", "sailing"),
    Map.entry("racing_yacht", "sailing"),
    Map.entry("floating_crane", "crane"),
    Map.entry("pontoon_crane", "crane"),
    Map.entry("barge", "barge"),
    Map.entry("pontoon", "barge"),
    Map.entry("warship", "warship"),
    Map.entry("frigate", "warship"),
    Map.entry("destroyer", "warship"),
    Map.entry("destroyer_escort", "warship"),
    Map.entry("battleship", "warship"),
    Map.entry("cruiser", "warship"),
    Map.entry("light_cruiser", "warship"),
    Map.entry("heavy_cruiser", "warship"),
    Map.entry("corvette", "warship"),
    Map.entry("aircraft_carrier", "warship"),
    Map.entry("minesweeper", "warship"),
    Map.entry("minelayer", "warship"),
    Map.entry("monitor", "warship"),
    Map.entry("ram_ship", "warship"),
    Map.entry("gunboat", "warship"),
    Map.entry("torpedo_boat", "warship"),
    Map.entry("landing_ship", "warship")
  );

  /** What a container terminal's ground is mapped as; not a site or a pier that names its cargo. */
  private static final Set<String> PORT_GROUND = Set.of("industrial", "harbour", "port", "commercial", "railway", "depot");

  /** What a storage tank holds that makes it a farm's open one. */
  private static final Set<String> SLURRY = Set.of("slurry", "manure");

  /** The structures of a farm by {@code man_made}, whether a building or not. */
  private static final Set<String> FARM_STRUCTURES = Set.of("silo", "storage_tank", "bunker_silo");

  /** From this mapped height on, in meters, a landmark is written at zoom 13; a wind turbine always is. */
  private static final double LANDMARK_Z13_HEIGHT = 40;

  /** Models' names longer than this are remarks. */
  private static final int MODEL_MAX_LENGTH = 40;

  private static final Pattern POWER = Pattern.compile("^\\s*(\\d+(?:[.,]\\d+)?)\\s*([kmg]?)wp?\\s*$");

  private static final double EARTH_CIRCUMFERENCE = 2 * Math.PI * 6_378_137;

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

  /** Lanes' arrows longer than this are cut: no real road has as many lanes. */
  private static final int LANES_MAX_LENGTH = 120;

  /**
   * A road's lanes' arrows as mapped, {@code |}-separated from left to right (such as
   * {@code left|through|through;right}), or null.
   */
  static String lanes(Object tag) {
    String value = text(tag);
    return value == null || value.strip().length() > LANES_MAX_LENGTH ? null : value.strip();
  }

  /** Whether a road is lit: {@code no} for no or a disused light, else {@code yes} for any time it is. */
  static String lit(Object tag) {
    String value = text(tag);
    if (value == null) {
      return null;
    }
    return switch (value.strip()) {
      case "no", "disused" -> "no";
      default -> "yes";
    };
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

  /** The first of a tag's values, separated by {@code ;}, that the map knows, as the map has it, or null. */
  private static String firstKnown(Object tag, Map<String, String> known) {
    if (!(tag instanceof String value)) {
      return null;
    }
    for (String part : value.split(";")) {
      String found = known.get(part.trim().toLowerCase(Locale.ROOT));
      if (found != null) {
        return found;
      }
    }
    return null;
  }

  /**
   * How a bridge is built: {@code suspension}, {@code cable-stayed}, {@code arch}, {@code truss},
   * {@code humpback} or {@code beam}, from {@code bridge:structure}, else from {@code bridge},
   * where older mapping has it (the Brooklyn Bridge); null where neither says it. Of several values
   * the first; {@code beam} only where no other is, since a {@code beam;arch} shows its arch.
   */
  static String bridgeStructure(SourceFeature feature) {
    String structure = feature.getString("bridge:structure");
    String known = coalesce(firstKnown(structure, BRIDGE_STRUCTURES),
      firstKnown(structure, Map.of("beam", "beam")));
    return known != null ? known : firstKnown(feature.getString("bridge"), BRIDGE_STRUCTURES);
  }

  /**
   * What the transportation layer's bridges carry at zoom 14, an outline ({@code man_made=bridge})
   * and the ways on one: {@code bridge_structure}, {@code bridge_kind} ({@code covered},
   * {@code viaduct} or {@code aqueduct}; not from {@code covered=yes}, which the lower of two decks
   * carries too) and {@code bridge_material}. A way's own {@code material} is not read: it may be
   * its surface's.
   */
  static void bridgeDetails(SourceFeature feature, FeatureCollector.Feature bridge, boolean isOutline) {
    bridge
      .setAttrWithMinzoom("bridge_structure", bridgeStructure(feature), 14)
      .setAttrWithMinzoom("bridge_kind", oneOf(feature.getString("bridge"), BRIDGE_KINDS), 14)
      .setAttrWithMinzoom("bridge_material", coalesce(
        isOutline ? firstKnown(feature.getString("material"), BRIDGE_MATERIALS) : null,
        firstKnown(feature.getString("bridge:material"), BRIDGE_MATERIALS)), 14);
  }

  /**
   * The points of bridges, zoom 14 only, into {@code bridge_point}: a support
   * ({@code bridge:support}), an area's or line's as its center, with the {@code kind}
   * {@code pylon} or {@code pier} and its {@code height}; and the room ships have under a bridge,
   * of the {@code kind} {@code clearance}, with the {@code clearance} in meters above the water, a
   * movable bridge's while it is closed.
   */
  private static void bridgePoints(SourceFeature feature, FeatureCollector features) {
    String support = firstKnown(feature.getString("bridge:support"), BRIDGE_SUPPORTS);
    if (support != null) {
      bridgePoint(feature, features)
        .setAttr("kind", support)
        .setAttr("height", meters(feature.getString("height")));
    }
    Double clearance = coalesce(meters(feature.getString("seamark:bridge:clearance_height")),
      meters(feature.getString("seamark:bridge:clearance_height_closed")));
    if (clearance != null && clearance > 0) {
      bridgePoint(feature, features)
        .setAttr("kind", "clearance")
        .setAttr("clearance", clearance);
    }
  }

  private static FeatureCollector.Feature bridgePoint(SourceFeature feature, FeatureCollector features) {
    return (feature.isPoint() ? features.point(BRIDGE_POINT_LAYER) : features.centroid(BRIDGE_POINT_LAYER))
      .setBufferPixels(BUFFER_SIZE)
      .setMinZoom(14);
  }

  /**
   * What an element is as a landmark, a structure seen from far away: {@code wind_turbine}
   * ({@code power=generator} with {@code generator:source=wind}), {@code chimney},
   * {@code cooling_tower} (also {@code tower:type=cooling}), {@code water_tower},
   * {@code communications_tower} (also {@code man_made=tower} with
   * {@code tower:type=communication}, as many television towers are mapped), {@code mast} (only one
   * for communication, see {@link #isCommunicationMast}) or {@code observation_tower}
   * ({@code man_made=tower} with {@code tower:type=observation}, or a watchtower that is a
   * viewpoint) or {@code windmill}; null for none.
   */
  static String landmark(SourceFeature feature) {
    if (feature.hasTag("power", "generator") && feature.hasTag("generator:source", "wind")) {
      return WIND_TURBINE;
    }
    if (feature.hasTag("tower:type", "cooling")) {
      return COOLING_TOWER;
    }
    if (feature.hasTag("man_made", "tower") && feature.hasTag("tower:type", "communication")) {
      return COMMUNICATIONS_TOWER;
    }
    if (feature.hasTag("man_made", "tower") && (feature.hasTag("tower:type", "observation") ||
      feature.hasTag("tower:type", "watchtower") && feature.hasTag("tourism", "viewpoint"))) {
      return OBSERVATION_TOWER;
    }
    if (isCommunicationMast(feature)) {
      return MAST;
    }
    return coalesce(oneOf(feature.getString("man_made"), LANDMARK_VALUES),
      oneOf(feature.getString("building"), LANDMARK_VALUES),
      oneOf(feature.getString("building:part"), LANDMARK_VALUES));
  }

  /**
   * Whether an element is a mast for communication: by {@code tower:type}, else by what it sends
   * ({@code communication:*=yes}) or a {@code telecom} tag. A mast that says nothing is left out, since
   * a third of all masts are lamps, and others flagpoles.
   */
  private static boolean isCommunicationMast(SourceFeature feature) {
    if (!feature.hasTag("man_made", "mast")) {
      return false;
    }
    String type = text(feature.getString("tower:type"));
    if (type != null) {
      return "communication".equals(type);
    }
    return feature.hasTag("telecom") || feature.tags().entrySet().stream()
      .anyMatch(tag -> tag.getKey().startsWith("communication:") && "yes".equals(tag.getValue()));
  }

  /**
   * What a building that says only {@code yes} is by its other tags, for its {@code kind}:
   * {@code shelter}, {@code silo}, {@code storage_tank}, {@code slurry_tank}, {@code bunker_silo},
   * {@code substation} or {@code ruins}; null where they say nothing either.
   */
  static String kindByOtherTags(SourceFeature feature) {
    if (feature.hasTag("amenity", "shelter")) {
      return "shelter";
    }
    String farmStructure = farmStructure(feature);
    if (farmStructure != null) {
      return farmStructure;
    }
    if (feature.hasTag("power", "substation")) {
      return "substation";
    }
    return feature.hasTag("ruins", "yes") || feature.hasTag("historic", "ruins") ? "ruins" : null;
  }

  /** A silo, a tank or a bunker silo; a tank for slurry or manure is a {@code slurry_tank}, or null. */
  private static String farmStructure(SourceFeature feature) {
    String kind = oneOf(feature.getString("man_made"), FARM_STRUCTURES);
    return "storage_tank".equals(kind) && oneOf(feature.getString("content"), SLURRY) != null ? "slurry_tank" : kind;
  }

  /**
   * The small structures of the countryside that are no building, which the {@code building} layer
   * therefore lacks, into {@code landmark_point} at zoom 14: a {@code substation} at a street (one of
   * a grid is a fenced ground, not a box), a {@code silo}, a {@code storage_tank}, a
   * {@code slurry_tank} and a {@code hunting_stand}, with {@code height} and {@code width} as a
   * landmark's. Not in the poi layer, for which the 2D map has icons.
   */
  private static String smallStructure(SourceFeature feature) {
    if (feature.hasTag("building") || feature.hasTag("building:part")) {
      return null;
    }
    if (feature.hasTag("amenity", "hunting_stand")) {
      return "hunting_stand";
    }
    if (feature.hasTag("power", "substation") &&
      (!feature.hasTag("substation") || feature.hasTag("substation", "minor_distribution"))) {
      return "substation";
    }
    String farmStructure = farmStructure(feature);
    return "bunker_silo".equals(farmStructure) ? null : farmStructure;
  }

  /** Whether myTracks Neo draws such a landmark from a model of its own. */
  static boolean isModelledLandmark(String landmark) {
    return landmark != null && MODELLED_LANDMARKS.contains(landmark);
  }

  /** A meter's length in the world's web mercator, a square of side 1, where the geometry lies. */
  private static double worldMeter(Geometry geometry) {
    double latitude = GeoUtils.getWorldLat(geometry.getCentroid().getY());
    return 1 / (EARTH_CIRCUMFERENCE * Math.cos(Math.toRadians(latitude)));
  }

  /** An area's smallest box: its sides in meters, its longer side's direction, and the share of it the area fills. */
  private record Box(double length, double width, int direction, double fill) {

    static Box of(Geometry area) {
      Coordinate[] corners = MinimumDiameter.getMinimumRectangle(area).getCoordinates();
      if (corners.length < 5) {
        return null;
      }
      double meter = worldMeter(area);
      double first = corners[0].distance(corners[1]) / meter;
      double second = corners[1].distance(corners[2]) / meter;
      if (first <= 0 || second <= 0) {
        return null;
      }
      Coordinate from = first >= second ? corners[0] : corners[1];
      Coordinate to = first >= second ? corners[1] : corners[2];
      // The world's y counts southwards.
      double degrees = Math.toDegrees(Math.atan2(to.x - from.x, from.y - to.y));
      return new Box(Math.max(first, second), Math.min(first, second), (int) Math.floorMod(Math.round(degrees), 180L),
        area.getArea() / (meter * meter) / (first * second));
    }
  }

  private static double tenths(double value) {
    return Math.round(value * 10) / 10.0;
  }

  /**
   * The shape of a windmill's outline, which tells its type where the map does not: {@code round},
   * {@code octagon} or {@code square}, else {@code other}, as of a mill mapped with its house. Told here
   * and not by the app, since a tile's border cuts outlines.
   */
  static String millOutline(Geometry area) {
    Box box = Box.of(area);
    if (box == null || !(area instanceof Polygon polygon) || box.length() > MILL_LONGEST * box.width()) {
      return "other";
    }
    Coordinate[] ring = polygon.getExteriorRing().getCoordinates();
    int count = ring.length - 1;
    int corners = 0;
    for (int i = 0; i < count; i++) {
      Coordinate before = ring[(i + count - 1) % count];
      Coordinate at = ring[i];
      Coordinate after = ring[(i + 1) % count];
      double turn = Math.atan2(after.y - at.y, after.x - at.x) - Math.atan2(at.y - before.y, at.x - before.x);
      if (Math.abs(Math.IEEEremainder(turn, 2 * Math.PI)) > CORNER_TURN) {
        corners++;
      }
    }
    if (corners == 4) {
      return box.fill() > 0.9 ? "square" : "other";
    }
    double rim = polygon.getExteriorRing().getLength();
    boolean isRound = 4 * Math.PI * polygon.getArea() / (rim * rim) > ROUNDNESS;
    // A finely drawn circle turns by less than a corner at each point.
    return !isRound ? "other" : corners == 8 ? "octagon" : "round";
  }

  /** Whether a windmill has its sails, 1 or 0, from {@code windmill:vanes}, or null where it does not say. */
  static Integer sails(Object tag) {
    if ("yes".equals(tag)) {
      return 1;
    }
    if ("no".equals(tag)) {
      return 0;
    }
    Double count = plainNumber(tag);
    return count == null ? null : count > 0 ? 1 : 0;
  }

  /**
   * What a windmill's point carries beside a landmark's sizes: its {@code mill_type} ({@code post},
   * {@code smock}, {@code tower} or {@code tjasker}), its {@code outline} (see {@link #millOutline}),
   * {@code sails}, and {@code disused} and {@code ruins} = 1.
   */
  private static void windmill(SourceFeature feature, FeatureCollector.Feature point) {
    String outline = null;
    if (!feature.isPoint()) {
      try {
        outline = millOutline(feature.worldGeometry());
      } catch (GeometryException e) {
        outline = "other";
      }
    }
    boolean isRuin = feature.hasTag("ruins", "yes") || feature.hasTag("historic", "ruins") ||
      feature.hasTag("building", "ruins");
    point
      .setAttr("mill_type", firstKnown(feature.getString("windmill:type"), MILL_TYPES))
      .setAttr("outline", outline)
      .setAttr("sails", sails(feature.getString("windmill:vanes")))
      .setAttr("disused", feature.hasTag("disused", "yes") || feature.hasTag("windmill:disused", "yes") ? 1 : null)
      .setAttr("ruins", isRuin ? 1 : null);
  }

  /**
   * Cranes and what they travel on, into {@code crane} at zoom 14, those that may be high and the
   * rails at zoom 13 too. The {@code kind} {@code crane} is a point, an area as its center, with its
   * {@code type} ({@code gantry}, {@code portal}, {@code floor}, {@code tower} or {@code lift}),
   * {@code category}, {@code height} and {@code radius} in meters and {@code colour}. An area is one
   * crane's foot or, more often, the strip on which cranes travel; it carries its smallest box:
   * {@code length} and {@code width} in meters, {@code direction} in degrees from north clockwise,
   * below 180, and {@code fill}, the share of the box it fills. The box and not the area, which a
   * tile's border would cut, and with it the strip on which the app puts its cranes. The
   * {@code kind} {@code rail} is a line: {@code man_made=crane_rail}, or an open way of
   * {@code man_made=crane}, as rails are mapped too.
   */
  private static void crane(SourceFeature feature, FeatureCollector features) {
    boolean isRail = feature.hasTag("man_made", "crane_rail");
    if (!isRail && !feature.hasTag("man_made", "crane")) {
      return;
    }
    if (isRail || !(feature.isPoint() || feature.canBePolygon())) {
      if (feature.canBeLine()) {
        features.line(CRANE_LAYER)
          .setBufferPixels(BUFFER_SIZE)
          .setMinZoom(13)
          .setAttr("kind", "rail");
      }
      return;
    }
    String type = firstKnown(feature.getString("crane:type"), CRANE_TYPES);
    String category = oneOf(feature.getString("seamark:crane:category"), CRANE_CATEGORIES);
    String colour = text(feature.getString("colour"));
    boolean isTall = (type != null && TALL_CRANES.contains(type)) || "container".equals(category);
    var point = (feature.isPoint() ? features.point(CRANE_LAYER) : features.centroid(CRANE_LAYER))
      .setBufferPixels(BUFFER_SIZE)
      .setMinZoom(isTall ? 13 : 14)
      .setAttr("kind", "crane")
      .setAttr("type", type)
      .setAttr("category", category)
      .setAttr("height", coalesce(meters(feature.getString("height")), meters(feature.getString("crane:height"))))
      .setAttr("radius", meters(feature.getString("crane:maxradius")))
      .setAttr("colour", colour != null ? colour.strip().toLowerCase(Locale.ROOT) : null);
    if (feature.isPoint()) {
      return;
    }
    try {
      Box box = Box.of(feature.worldGeometry());
      if (box != null) {
        point
          .setAttr("length", tenths(box.length()))
          .setAttr("width", tenths(box.width()))
          .setAttr("direction", box.direction())
          .setAttr("fill", Math.round(box.fill() * 100) / 100.0);
      }
    } catch (GeometryException e) {
      // Without its box it is a crane at its place, as a node is.
    }
  }

  /**
   * The areas of container terminals and depots of containers, in the layer of the cranes, whose ground
   * myTracks Neo's 3D world fills with stacks (change {@code build-port-cranes}): the map holds no
   * containers. Not a class of the {@code landuse} layer, of which the app paints every one it does not
   * know over the ground. Their {@code direction} is told here, as a tile's border cuts the area, and
   * the stacks run on from one tile into the next.
   */
  private static void containerTerminal(SourceFeature feature, FeatureCollector features) {
    if (!isContainerTerminal(feature)) {
      return;
    }
    var terminal = features.polygon(CRANE_LAYER)
      .setBufferPixels(BUFFER_SIZE)
      .setMinZoom(14)
      .setAttr("kind", "terminal");
    try {
      Box box = Box.of(feature.worldGeometry());
      if (box != null) {
        terminal.setAttr("direction", box.direction());
      }
    } catch (GeometryException e) {
      // Its stacks run north and south.
    }
  }

  /**
   * The areas of campsites and caravan sites, whose ground myTracks Neo's 3D world fills with tents,
   * caravans and motorhomes (change {@code improve-3d-old-towns-and-campsites}): the {@code poi} layer
   * holds only a point of each. In a layer of their own, as the app paints every class of
   * {@code landuse} it does not know over the ground. Their {@code direction} is the whole area's, as a
   * tile's border cuts it and the rows run on from one tile into the next.
   */
  private static void campsite(SourceFeature feature, FeatureCollector features) {
    if (!feature.hasTag("tourism", "camp_site", "caravan_site") || feature.isPoint() || !feature.canBePolygon() ||
      feature.hasTag("building") || feature.hasTag("building:part")) {
      return;
    }
    var campsite = features.polygon(CAMPSITE_LAYER)
      .setBufferPixels(BUFFER_SIZE)
      .setMinZoom(14)
      .setAttr("kind", feature.getString("tourism"))
      .setAttr("tents", yesOrNo(feature, "tents"))
      // Apart from each other: a site for motorhomes alone is a caravan_site with caravans=no.
      .setAttr("caravans", yesOrNo(feature, "caravans"))
      .setAttr("motorhomes", yesOrNo(feature, "motorhome"))
      .setAttr("static_caravans", yesOrNo(feature, "static_caravans", "permanent_camping"));
    // A scouts' meadow or a clearing in the wild: nobody drives there with a caravan or a motorhome.
    if (feature.hasTag("backcountry", "yes") || feature.hasTag("scout", "yes")) {
      campsite.setAttr("caravans", 0).setAttr("motorhomes", 0);
    }
    try {
      Box box = Box.of(feature.worldGeometry());
      if (box != null) {
        campsite.setAttr("direction", box.direction());
      }
    } catch (GeometryException e) {
      // Its rows run north and south.
    }
  }

  /** 1 where one of the tags says yes (or how many, or only them), 0 where none does and one says no, else null. */
  private static Integer yesOrNo(SourceFeature feature, String... keys) {
    Integer answer = null;
    for (String key : keys) {
      String value = feature.getString(key);
      if (value == null) {
        continue;
      }
      if (!"no".equals(value) && !"0".equals(value)) {
        return 1;
      }
      answer = 0;
    }
    return answer;
  }

  private static boolean isContainerTerminal(SourceFeature feature) {
    if (feature.isPoint() || !feature.canBePolygon() || feature.hasTag("building") || feature.hasTag("building:part") ||
      feature.hasTag("natural") || feature.hasTag("landuse", "construction", "proposed", "brownfield", "greenfield")) {
      return false;
    }
    if (feature.hasTag("man_made", "container_terminal") || feature.hasTag("industrial", "container_terminal") ||
      feature.hasTag("railway", "container_terminal")) {
      return true;
    }
    String ground = feature.getString("landuse");
    return ground != null && PORT_GROUND.contains(ground) &&
      (feature.hasTag("depot", "container") || holdsContainers(feature.getString("cargo")));
  }

  /** Whether {@code container} is among the cargoes of a list as {@code container;bulk}. */
  private static boolean holdsContainers(String cargo) {
    if (cargo != null) {
      for (String value : cargo.split(";")) {
        if (value.strip().startsWith("container")) {
          return true;
        }
      }
    }
    return false;
  }

  /** The highest of a tag's voltages, separated by {@code ;}, in whole kilovolts, at least 1, or null. */
  static Integer kilovolts(Object tag) {
    if (!(tag instanceof String value)) {
      return null;
    }
    double highest = 0;
    for (String part : value.split(";")) {
      Double volts = plainNumber(part);
      if (volts != null && volts / 1_000 <= HIGHEST_VOLTAGE) {
        highest = Math.max(highest, volts / 1_000);
      }
    }
    return highest > 0 ? (int) Math.max(1, Math.round(highest)) : null;
  }

  /** The sum of a tag's counts, separated by {@code ;}, as of the cables of a line's circuits, or null. */
  static Integer sum(Object tag) {
    if (!(tag instanceof String value)) {
      return null;
    }
    int sum = 0;
    for (String part : value.split(";")) {
      Integer count = count(part);
      sum += count != null ? count : 0;
    }
    return sum > 0 ? sum : null;
  }

  /**
   * The overhead power lines, into {@code power_line} (change {@code build-power-lines} of myTracks Neo),
   * by {@code kind}: at zooms 13 and 14 a {@code line} ({@code power=line}) with every node, since these are its
   * pylons, as an aerialway's are, and a {@code tower} as a point only where it tells more than that it is one,
   * as the lines' nodes say that already for 18 million of them. At zoom 14 a {@code portal}, and what a
   * substation holds: its ground ({@code substation}) with its {@code area} and the {@code direction} of its
   * smallest box, which a tile's border would cut, its {@code busbar} and {@code bay} lines, and each
   * {@code transformer}. A layer of its own, as every version of the app and the map's styles read
   * {@code transportation}.
   */
  private static void powerLine(SourceFeature feature, FeatureCollector features) {
    String power = feature.getString("power");
    if (power == null || oneOf(feature.getString("location"), HIDDEN_LOCATIONS) != null) {
      return;
    }
    switch (power) {
      case "line", "busbar" -> {
        if (!feature.canBeLine() || feature.hasTag("tunnel", "yes")) {
          return;
        }
        boolean isBay = feature.hasTag("line", "bay");
        boolean isBusbar = "busbar".equals(power) || feature.hasTag("line", "busbar", "bus");
        features.line(POWER_LINE_LAYER)
          .setBufferPixels(BUFFER_SIZE)
          .setMinZoom(isBay || isBusbar ? 14 : 13)
          .setMinPixelSize(0)
          // The pylons stand almost on one straight line and would be dropped.
          .setPixelToleranceAtAllZooms(0)
          .setAttr("kind", isBusbar ? "busbar" : isBay ? "bay" : "line")
          .setAttr("voltage", kilovolts(feature.getString("voltage")))
          .setAttr("cables", isBay || isBusbar ? null : sum(feature.getString("cables")));
      }
      case "tower" -> {
        String design = firstKnown(feature.getString("design"), PYLON_DESIGNS);
        String structure = firstKnown(feature.getString("structure"), PYLON_STRUCTURES);
        Double height = meters(feature.getString("height"));
        String colour = text(feature.getString("colour"));
        if (feature.isPoint() && (design != null || structure != null || height != null || colour != null)) {
          features.point(POWER_LINE_LAYER)
            .setBufferPixels(BUFFER_SIZE)
            .setMinZoom(13)
            .setAttr("kind", "tower")
            .setAttr("design", design)
            .setAttr("structure", structure)
            .setAttr("height", height)
            .setAttr("colour", colour != null ? colour.strip().toLowerCase(Locale.ROOT) : null);
        }
      }
      case "portal" -> {
        // A few are mapped as the line from one of their feet to the other.
        if (feature.isPoint() || feature.canBeLine()) {
          (feature.isPoint() ? features.point(POWER_LINE_LAYER) : features.line(POWER_LINE_LAYER).setMinPixelSize(0))
            .setBufferPixels(BUFFER_SIZE)
            .setMinZoom(14)
            .setAttr("kind", "portal");
        }
      }
      case "transformer" -> {
        if ((feature.isPoint() || feature.canBePolygon()) && !isBuilding(feature) && !feature.hasTag("location", "platform") &&
          oneOf(feature.getString("transformer"), SMALL_TRANSFORMERS) == null) {
          (feature.isPoint() ? features.point(POWER_LINE_LAYER) : features.centroid(POWER_LINE_LAYER))
            .setBufferPixels(BUFFER_SIZE)
            .setMinZoom(14)
            .setAttr("kind", "transformer")
            .setAttr("voltage", kilovolts(feature.getString("voltage")));
        }
      }
      case "substation" -> substationGround(feature, features);
      default -> {
        // Generators are landmarks, and what else there is of power is not drawn.
      }
    }
  }

  /** A substation's ground, see {@link #powerLine}: no building, and no hut at a street. */
  private static void substationGround(SourceFeature feature, FeatureCollector features) {
    Double area = isBuilding(feature) || feature.hasTag("substation", "minor_distribution") ? null : squareMeters(feature);
    if (area == null || (!feature.hasTag("substation") && area < SUBSTATION_GROUND)) {
      return;
    }
    var ground = features.polygon(POWER_LINE_LAYER)
      .setBufferPixels(BUFFER_SIZE)
      .setMinZoom(14)
      .setAttr("kind", "substation")
      .setAttr("voltage", kilovolts(feature.getString("voltage")))
      .setAttr("area", (int) Math.max(1, Math.round(area)));
    try {
      Box box = Box.of(feature.worldGeometry());
      if (box != null) {
        ground.setAttr("direction", box.direction());
      }
    } catch (GeometryException e) {
      // What the app adds to it stands north and south.
    }
  }

  private static boolean isBuilding(SourceFeature feature) {
    return feature.hasTag("building") || feature.hasTag("building:part");
  }

  /** Whether an element is mapped as a ship by a tag other than its building value; a wreck is none. */
  private static boolean isShip(SourceFeature feature) {
    return feature.hasTag("historic", "ship") || feature.hasTag("man_made", "ship");
  }

  /**
   * The kind of a ship ({@code submarine}, {@code tug}, {@code cargo}, {@code passenger}, {@code lightship},
   * {@code sailing}, {@code crane}, {@code barge} or {@code warship}) by its {@code ship:type}; {@code ship} for
   * a building of another value that is mapped as a ship without a known type, which nothing else tells;
   * null for every other element.
   */
  static String shipType(SourceFeature feature) {
    boolean isMarked = isShip(feature);
    boolean isShipBuilding = feature.hasTag("building", "ship");
    if (!isMarked && !isShipBuilding && !feature.hasTag("building", "houseboat")) {
      return null;
    }
    String mapped = feature.getString("ship:type");
    String type = mapped == null ? null : firstKnown(mapped.strip().replace(' ', '_'), SHIP_TYPES);
    return type != null ? type : isMarked && isBuilding(feature) && !isShipBuilding ? "ship" : null;
  }

  /**
   * A ship that lies moored or ashore for good and is mapped as no building, into {@code landmark_point} at zoom
   * 14 (change {@code build-moored-ships}): {@code kind} = {@code ship} with its {@code ship_type}, its
   * {@code length}, {@code width} and {@code direction} from an area's smallest box, as a crane's, and
   * {@code height} and {@code colour}. A node says no direction and mostly no size; it is written only with a
   * mapped length, since most mark a ship that is mapped as a building, too.
   */
  private static void ship(SourceFeature feature, FeatureCollector features) {
    if (!isShip(feature) || isBuilding(feature) || !(feature.isPoint() || feature.canBePolygon())) {
      return;
    }
    Double length = meters(feature.getString("length"));
    Double width = meters(feature.getString("width"));
    Integer direction = null;
    if (!feature.isPoint()) {
      try {
        Box box = Box.of(feature.worldGeometry());
        length = box != null ? (Double) tenths(box.length()) : length;
        width = box != null ? (Double) tenths(box.width()) : width;
        direction = box != null ? (Integer) box.direction() : null;
      } catch (GeometryException e) {
        // Its mapped length, if it has one.
      }
    }
    if (length == null) {
      return;
    }
    String colour = text(feature.getString("colour"));
    (feature.isPoint() ? features.point(LANDMARK_POINT_LAYER) : features.centroid(LANDMARK_POINT_LAYER))
      .setBufferPixels(BUFFER_SIZE)
      .setMinZoom(14)
      .setAttr("kind", "ship")
      .setAttr("ship_type", shipType(feature))
      .setAttr("length", length)
      .setAttr("width", width)
      .setAttr("direction", direction)
      .setAttr("height", meters(feature.getString("height")))
      .setAttr("colour", colour != null ? colour.strip().toLowerCase(Locale.ROOT) : null);
  }

  /** A power in whole kilowatts, from W, kW, MW or GW, or null: {@code yes} says nothing. */
  static Integer kilowatts(Object tag) {
    if (!(tag instanceof String value)) {
      return null;
    }
    Matcher matcher = POWER.matcher(value.toLowerCase(Locale.ROOT));
    if (!matcher.matches()) {
      return null;
    }
    double number = Double.parseDouble(matcher.group(1).replace(',', '.'));
    double kilowatts = switch (matcher.group(2)) {
      case "k" -> number;
      case "m" -> number * 1_000;
      case "g" -> number * 1_000_000;
      default -> number / 1_000;
    };
    return kilowatts > 0 && kilowatts < 1_000_000 ? (int) Math.max(1, Math.round(kilowatts)) : null;
  }

  /** An area's size on the ground in square meters, or null for one that has none. */
  static Double squareMeters(SourceFeature feature) {
    if (feature.isPoint() || !feature.canBePolygon()) {
      return null;
    }
    try {
      double latitude = GeoUtils.getWorldLat(feature.worldGeometry().getCentroid().getY());
      // The world's web mercator is a square of side 1, stretched by the latitude.
      double side = EARTH_CIRCUMFERENCE * Math.cos(Math.toRadians(latitude));
      double area = feature.area() * side * side;
      return area > 0 ? area : null;
    } catch (GeometryException e) {
      return null;
    }
  }

  /**
   * A landmark into {@code landmark_point}, an area as its center: its {@code kind}, its sizes in
   * meters ({@code height}, {@code hub_height}, {@code rotor_diameter} and {@code width}, an area's
   * that of the circle of its size), a turbine's {@code power} in kW, {@code model} and
   * {@code axis}, a tower's or mast's {@code construction}, and the {@code material} and
   * {@code colour} as mapped. Zoom 14, and zoom 13 for
   * those seen from far: wind turbines, and others whose height is mapped and
   * {@link #LANDMARK_Z13_HEIGHT} or more. Both zooms carry the same, since the far model is to be
   * the near one. The app decides what is large and what a model's name says, so that trying other
   * values needs no build of the planet. The small structures ({@link #smallStructure}) come the same
   * way, at zoom 14 only, and so do windmills, which are lower (a mapped height of 40 m or more is
   * mostly one above the sea).
   */
  private static void landmarkPoint(SourceFeature feature, FeatureCollector features) {
    String landmark = landmark(feature);
    String kind = landmark != null ? landmark : smallStructure(feature);
    if (kind == null || !(feature.isPoint() || feature.canBePolygon())) {
      return;
    }
    boolean isTurbine = WIND_TURBINE.equals(kind);
    Double height = coalesce(meters(feature.getString("height")), meters(feature.getString("building:height")),
      meters(feature.getString("seamark:landmark:height")));
    Double width = coalesce(meters(feature.getString("diameter")), meters(feature.getString("width")));
    Double area = width == null ? squareMeters(feature) : null;
    if (area != null) {
      width = Math.round(2 * Math.sqrt(area / Math.PI) * 10) / 10.0;
    }
    String model = text(feature.getString("model"));
    String material = coalesce(text(feature.getString("material")), text(feature.getString("building:material")),
      firstKnown(feature.getString("tower:construction"), CONSTRUCTION_MATERIALS));
    String colour = coalesce(text(feature.getString("colour")), text(feature.getString("building:colour")),
      text(feature.getString("seamark:landmark:colour")));
    var point = (feature.isPoint() ? features.point(LANDMARK_POINT_LAYER) : features.centroid(LANDMARK_POINT_LAYER))
      .setBufferPixels(BUFFER_SIZE)
      .setMinZoom(isTurbine || (landmark != null && !WINDMILL.equals(landmark) && height != null && height >= LANDMARK_Z13_HEIGHT) ? 13 : 14)
      .setAttr("kind", kind)
      .setAttr("height", height)
      .setAttr("material", material != null ? material.strip().toLowerCase(Locale.ROOT) : null)
      .setAttr("colour", colour != null ? colour.strip().toLowerCase(Locale.ROOT) : null);
    if (isTurbine) {
      point
        .setAttr("hub_height", meters(feature.getString("height:hub")))
        .setAttr("rotor_diameter", meters(feature.getString("rotor:diameter")))
        .setAttr("power", kilowatts(feature.getString("generator:output:electricity")))
        .setAttr("model", model != null && model.strip().length() <= MODEL_MAX_LENGTH ? model.strip() : null)
        .setAttr("axis", feature.hasTag("generator:type", "vertical_axis") ? "vertical" : null);
    } else {
      point
        .setAttr("width", width)
        .setAttr("construction", CONSTRUCTED.contains(kind) ?
          firstKnown(feature.getString("tower:construction"), CONSTRUCTIONS) : null);
      if (WINDMILL.equals(kind)) {
        windmill(feature, point);
      }
    }
  }

  /** Whether a highway is a building passage or covered, which OpenMapTiles' brunnel calls a tunnel. */
  static boolean isPassage(SourceFeature feature) {
    String covered = feature.getString("covered");
    return "building_passage".equals(feature.getString("tunnel")) || (covered != null && COVERED.contains(covered));
  }

  /** Whether an element is mapped as a lighthouse by a tag other than its building value. */
  static boolean isLighthouse(SourceFeature feature) {
    return "lighthouse".equals(feature.getString("man_made")) || "lighthouse".equals(feature.getString("tower:type"));
  }

  /**
   * What tells a lighthouse and how it is painted, at zoom 14: {@code lighthouse} = 1,
   * {@code mark_colour} (the seamark's colours as mapped, lower case, a list joined by
   * {@code ;}) and {@code mark_pattern} (how they are laid, one of the scheme's values only).
   */
  static void lighthouseMarks(SourceFeature feature, FeatureCollector.Feature lighthouse) {
    String colour = text(feature.getString("seamark:landmark:colour"));
    lighthouse
      .setAttrWithMinzoom("lighthouse", 1, 14)
      .setAttrWithMinzoom("mark_colour", colour != null ? colour.trim().toLowerCase(Locale.ROOT) : null, 14)
      .setAttrWithMinzoom("mark_pattern",
        oneOf(feature.getString("seamark:landmark:colour_pattern"), MARK_PATTERNS), 14);
  }

  /**
   * A lighthouse mapped without a building ({@code man_made=lighthouse} and neither
   * {@code building} nor {@code building:part}), into the {@code building} layer at zoom 14: a
   * node as a point, since two thirds of a coast's lighthouses are nodes alone (the lights on
   * mole heads), and an area as a polygon with the heights as drawn that a building gets. Both
   * with {@code height} in meters (else {@code building:height}, else the seamark's),
   * {@code colour} ({@code building:colour}, else {@code colour}) and the marks. Returns whether
   * the element was one.
   */
  private static boolean lighthouse(SourceFeature feature, FeatureCollector features) {
    if (!"lighthouse".equals(feature.getString("man_made"))
      || feature.hasTag("building") || feature.hasTag("building:part")) {
      return false;
    }
    FeatureCollector.Feature lighthouse;
    Double height = coalesce(meters(feature.getString("height")), meters(feature.getString("building:height")),
      meters(feature.getString("seamark:landmark:height")));
    if (feature.isPoint()) {
      lighthouse = features.point(OpenMapTilesSchema.Building.LAYER_NAME);
    } else if (feature.canBePolygon()) {
      int renderHeight = Building.renderHeight(height, plainNumber(feature.getString("building:levels")));
      int renderMinHeight = Building.renderMinHeight(coalesce(meters(feature.getString("min_height")),
        meters(feature.getString("building:min_height"))), null);
      lighthouse = features.polygon(OpenMapTilesSchema.Building.LAYER_NAME)
        .setAttr(OpenMapTilesSchema.Building.Fields.RENDER_HEIGHT, renderHeight)
        .setAttr(OpenMapTilesSchema.Building.Fields.RENDER_MIN_HEIGHT, renderMinHeight)
        .setSortKey(renderHeight);
    } else {
      return false;
    }
    String colour = coalesce(text(feature.getString("building:colour")), text(feature.getString("colour")));
    lighthouse
      .setBufferPixels(OpenMapTilesSchema.Building.BUFFER_SIZE)
      .setMinZoom(14)
      .setAttr("height", height)
      .setAttr(OpenMapTilesSchema.Building.Fields.COLOUR, colour != null ? colour.toLowerCase(Locale.ROOT) : null);
    lighthouseMarks(feature, lighthouse);
    return true;
  }

  /**
   * The road points and trees, from every OSM element: a node tagged as traffic signals or a
   * crossing becomes a point of {@code road_point} with its {@code kind} (and a crossing's
   * {@code crossing}), a crossing of a railway one of kind {@code level_crossing} (a road's) or
   * {@code rail_crossing} (a path's) with its {@code barrier} and {@code light}; a tree ({@code natural=tree}) a point and a row of trees
   * ({@code natural=tree_row}) a line of {@code tree}, with {@code leaf_type}, {@code genus} and
   * {@code height} and {@code crown} (the crown's diameter) in meters. Zoom 14 only. Before them
   * the points of bridges, the landmarks, cranes, power lines and ships, which may be anything else as well.
   */
  static void process(SourceFeature feature, FeatureCollector features) {
    bridgePoints(feature, features);
    landmarkPoint(feature, features);
    crane(feature, features);
    containerTerminal(feature, features);
    campsite(feature, features);
    powerLine(feature, features);
    ship(feature, features);
    if (lighthouse(feature, features)) {
      return;
    }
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
