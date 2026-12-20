/*
Copyright (c) 2021, MapTiler.com & OpenMapTiles contributors.
All rights reserved.

Code license: BSD 3-Clause License

Redistribution and use in source and binary forms, with or without
modification, are permitted provided that the following conditions are met:

* Redistributions of source code must retain the above copyright notice, this
  list of conditions and the following disclaimer.

* Redistributions in binary form must reproduce the above copyright notice,
  this list of conditions and the following disclaimer in the documentation
  and/or other materials provided with the distribution.

* Neither the name of the copyright holder nor the names of its
  contributors may be used to endorse or promote products derived from
  this software without specific prior written permission.

THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE
DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE LIABLE
FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL
DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR
SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER
CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY,
OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE
OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.

Design license: CC-BY 4.0

See https://github.com/openmaptiles/openmaptiles/blob/master/LICENSE.md for details on usage
*/
package org.openmaptiles.layers;

import static com.onthegomap.planetiler.util.MemoryEstimator.CLASS_HEADER_BYTES;
import static com.onthegomap.planetiler.util.MemoryEstimator.POINTER_BYTES;
import static com.onthegomap.planetiler.util.MemoryEstimator.estimateSize;
import static java.util.Map.entry;
import static org.openmaptiles.util.Utils.*;

import com.onthegomap.planetiler.FeatureCollector;
import com.onthegomap.planetiler.FeatureMerge;
import com.onthegomap.planetiler.VectorTile;
import com.onthegomap.planetiler.config.PlanetilerConfig;
import com.onthegomap.planetiler.expression.MultiExpression;
import com.onthegomap.planetiler.geo.GeoUtils;
import com.onthegomap.planetiler.geo.GeometryException;
import com.onthegomap.planetiler.reader.SourceFeature;
import com.onthegomap.planetiler.reader.osm.OsmElement;
import com.onthegomap.planetiler.reader.osm.OsmReader;
import com.onthegomap.planetiler.reader.osm.OsmRelationInfo;
import com.onthegomap.planetiler.stats.Stats;
import com.onthegomap.planetiler.util.MemoryEstimator;
import com.onthegomap.planetiler.util.Parse;
import com.onthegomap.planetiler.util.Translations;
import com.onthegomap.planetiler.util.ZoomFunction;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.LineString;
import org.locationtech.jts.geom.prep.PreparedGeometry;
import org.locationtech.jts.geom.prep.PreparedGeometryFactory;
import org.openmaptiles.OpenMapTilesProfile;
import org.openmaptiles.generated.OpenMapTilesSchema;
import org.openmaptiles.generated.Tables;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Defines the logic for generating map elements for roads, shipways, railroads, and paths in the {@code transportation}
 * layer from source features.
 * <p>
 * This class is ported to Java from
 * <a href="https://github.com/openmaptiles/openmaptiles/tree/master/layers/transportation">OpenMapTiles transportation
 * sql files</a>.
 */
public class Transportation implements
  OpenMapTilesSchema.Transportation,
  Tables.OsmAerialwayLinestring.Handler,
  Tables.OsmHighwayLinestring.Handler,
  Tables.OsmRailwayLinestring.Handler,
  Tables.OsmShipwayLinestring.Handler,
  Tables.OsmHighwayPolygon.Handler,
  OpenMapTilesProfile.NaturalEarthProcessor,
  OpenMapTilesProfile.FeaturePostProcessor,
  OpenMapTilesProfile.OsmRelationPreprocessor,
  OpenMapTilesProfile.OsmAllProcessor,
  OpenMapTilesProfile.IgnoreWikidata {

  /*
   * Generates the shape for roads, trails, ferries, railways with detailed
   * attributes for rendering, but not any names.  The transportation_name
   * layer includes names, but less detailed attributes.
   */

  private static final Logger LOGGER = LoggerFactory.getLogger(Transportation.class);
  private static final Pattern GREAT_BRITAIN_REF_NETWORK_PATTERN = Pattern.compile("^[AM][0-9AM()]+");
  private static final MultiExpression.Index<String> classMapping = FieldMappings.Class.index();
  private static final Set<String> YES_NO = Set.of("yes", "no");
  private static final Set<String> RAILWAY_RAIL_VALUES = Set.of(
    FieldValues.SUBCLASS_RAIL,
    FieldValues.SUBCLASS_NARROW_GAUGE,
    FieldValues.SUBCLASS_PRESERVED,
    FieldValues.SUBCLASS_FUNICULAR
  );
  private static final Set<String> RAILWAY_TRANSIT_VALUES = Set.of(
    FieldValues.SUBCLASS_SUBWAY,
    FieldValues.SUBCLASS_LIGHT_RAIL,
    FieldValues.SUBCLASS_MONORAIL,
    FieldValues.SUBCLASS_TRAM
  );
  private static final Set<String> SERVICE_VALUES = Set.of(
    FieldValues.SERVICE_SPUR,
    FieldValues.SERVICE_YARD,
    FieldValues.SERVICE_SIDING,
    FieldValues.SERVICE_CROSSOVER,
    FieldValues.SERVICE_DRIVEWAY,
    FieldValues.SERVICE_ALLEY,
    FieldValues.SERVICE_PARKING_AISLE
  );
  private static final Set<String> SURFACE_UNPAVED_VALUES = Set.of(
    "unpaved", "compacted", "dirt", "earth", "fine_gravel", "grass", "grass_paver", "gravel", "gravel_turf", "ground",
    "ice", "mud", "pebblestone", "salt", "sand", "snow", "woodchips"
  );
  private static final Set<String> SURFACE_PAVED_VALUES = Set.of(
    "paved", "asphalt", "cobblestone", "concrete", "concrete:lanes", "concrete:plates", "metal",
    "paving_stones", "sett", "unhewn_cobblestone", "wood"
  );
  private static final Set<String> ACCESS_NO_VALUES = Set.of(
    "private", "no"
  );
  private static final ZoomFunction.MeterToPixelThresholds MIN_LENGTH = ZoomFunction.meterThresholds()
    .put(7, 50)
    .put(6, 100)
    .put(5, 500)
    .put(4, 1_000);
  // ORDER BY network_type, network, LENGTH(ref), ref)
  private static final Comparator<RouteRelation> RELATION_ORDERING = Comparator
    .<RouteRelation>comparingInt(
      r -> r.networkType() != null ? r.networkType.ordinal() : Integer.MAX_VALUE)
    .thenComparing(routeRelation -> coalesce(routeRelation.network(), ""))
    .thenComparingInt(r -> r.ref().length())
    .thenComparing(RouteRelation::ref);
  private static final Set<Integer> ONEWAY_VALUES = Set.of(-1, 1);
  private static final String LIMIT_MERGE_TAG = "__limit_merge";
  private final AtomicBoolean loggedNoGb = new AtomicBoolean(false);
  private final boolean z13Paths;
  private final Map<String, Integer> MINZOOMS;
  private final Stats stats;
  private final PlanetilerConfig config;
  private PreparedGeometry greatBritain = null;

  public Transportation(Translations translations, PlanetilerConfig config, Stats stats) {
    this.config = config;
    this.stats = stats;
    z13Paths = config.arguments().getBoolean(
      "transportation_z13_paths",
      "transportation(_name) layer: show all paths on z13",
      false
    );
    MINZOOMS = Map.ofEntries(
      entry(FieldValues.CLASS_PATH, 11),
      entry(FieldValues.CLASS_TRACK, 11),
      entry(FieldValues.CLASS_SERVICE, 11),
      entry(FieldValues.CLASS_MINOR, 11),
      entry(FieldValues.CLASS_RACEWAY, 13),
      entry(FieldValues.CLASS_TERTIARY, 10),
      entry(FieldValues.CLASS_BUSWAY, 11),
      entry(FieldValues.CLASS_BUS_GUIDEWAY, 11),
      entry(FieldValues.CLASS_SECONDARY, 9),
      entry(FieldValues.CLASS_PRIMARY, 7),
      entry(FieldValues.CLASS_TRUNK, 5),
      entry(FieldValues.CLASS_MOTORWAY, 4)
    );
  }

  /** Returns a value for {@code surface} tag constrained to a small set of known values from raw OSM data. */
  private static String surface(String value) {
    return value == null ? null : SURFACE_PAVED_VALUES.contains(value) ? FieldValues.SURFACE_PAVED :
      SURFACE_UNPAVED_VALUES.contains(value) ? FieldValues.SURFACE_UNPAVED : null;
  }

  /** Returns a value for {@code access} tag constrained to a small set of known values from raw OSM data. */
  private static String access(String value) {
    return value == null ? null : ACCESS_NO_VALUES.contains(value) ? "no" : null;
  }

  /** Returns a value for {@code service} tag constrained to a small set of known values from raw OSM data. */
  private static String service(String value) {
    return (value == null || !SERVICE_VALUES.contains(value)) ? null : value;
  }

  private static String railwayClass(String value) {
    return value == null ? null :
      RAILWAY_RAIL_VALUES.contains(value) ? "rail" :
      RAILWAY_TRANSIT_VALUES.contains(value) ? "transit" : null;
  }

  static String highwayClass(String highway, String publicTransport, String construction, String manMade) {
    return (!nullOrEmpty(highway) || !nullOrEmpty(publicTransport)) ? classMapping.getOrElse(Map.of(
      "highway", coalesce(highway, ""),
      "public_transport", coalesce(publicTransport, ""),
      "construction", coalesce(construction, "")
    ), null) : isBridgeOrPier(manMade) ? manMade : null;
  }

  static String highwaySubclass(String highwayClass, String publicTransport, String highway) {
    return FieldValues.CLASS_PATH.equals(highwayClass) ? coalesce(nullIfEmpty(publicTransport), highway) : null;
  }

  static boolean isFootwayOrSteps(String highway) {
    return "footway".equals(highway) || "steps".equals(highway);
  }

  static boolean isLink(String highway) {
    return highway != null && highway.endsWith("_link");
  }

  private static boolean isResidentialOrUnclassified(String highway) {
    return "residential".equals(highway) || "unclassified".equals(highway);
  }

  private static boolean isDrivewayOrParkingAisle(String service) {
    return FieldValues.SERVICE_PARKING_AISLE.equals(service) || FieldValues.SERVICE_DRIVEWAY.equals(service);
  }

  private static boolean isBridgeOrPier(String manMade) {
    return "bridge".equals(manMade) || "pier".equals(manMade);
  }

  @Override
  public void processNaturalEarth(String table, SourceFeature feature,
    FeatureCollector features) {
    if ("ne_10m_admin_0_countries".equals(table) && feature.hasTag("iso_a2", "GB")) {
      // multiple threads call this method concurrently, GB polygon *should* only be found
      // once, but just to be safe synchronize updates to that field
      synchronized (this) {
        try {
          Geometry boundary = feature.polygon().buffer(GeoUtils.metersToPixelAtEquator(0, 10_000) / 256d);
          greatBritain = PreparedGeometryFactory.prepare(boundary);
        } catch (GeometryException e) {
          LOGGER.error("Failed to get Great Britain Polygon: " + e);
        }
      }
    }
  }

  @Override
  public List<OsmRelationInfo> preprocessOsmRelation(OsmElement.Relation relation) {
    List<OsmRelationInfo> result = new ArrayList<>(1);
    // For routing in the myTracks app: the marked routes a way belongs to (see process).
    // Planetiler keeps one info per relation id, the last one returned, so a hiking route that also
    // gets a RouteRelation carries its MarkedRoute inside it; returned on its own it would be
    // replaced, and ways would lose route_hiking on every hiking route with a network or symbol.
    MarkedRoute marked = MarkedRoute.from(relation);
    boolean markedIncluded = false;
    if (relation.hasTag("route", "road", "hiking")) {
      RouteNetwork networkType = null;
      String network = relation.getString("network");
      String ref = relation.getString("ref");

      if ("US:I".equals(network)) {
        networkType = RouteNetwork.US_INTERSTATE;
      } else if ("US:US".equals(network)) {
        networkType = RouteNetwork.US_HIGHWAY;
      } else if (network != null && network.length() == 5 && network.startsWith("US:")) {
        networkType = RouteNetwork.US_STATE;
      } else if (network != null && network.startsWith("CA:transcanada")) {
        networkType = RouteNetwork.CA_TRANSCANADA;
      }

      int rank = switch (coalesce(network, "")) {
        case "iwn", "nwn", "rwn" -> 1;
        case "lwn" -> 2;
        default -> (relation.hasTag("osmc:symbol") || relation.hasTag("colour")) ? 2 : 3;
      };

      if (network != null || rank < 3) {
        result.add(new RouteRelation(coalesce(ref, ""), network, networkType, (byte) rank, marked, relation.id()));
        markedIncluded = true;
      }
    }
    if (marked != null && !markedIncluded) {
      result.add(marked);
    }
    return result.isEmpty() ? null : result;
  }

  List<RouteRelation> getRouteRelations(Tables.OsmHighwayLinestring element) {
    String ref = element.ref();
    List<OsmReader.RelationMember<RouteRelation>> relations = element.source().relationInfo(RouteRelation.class);
    List<RouteRelation> result = new ArrayList<>(relations.size() + 1);
    for (var relationMember : relations) {
      var relation = relationMember.relation();
      // avoid duplicates - list should be very small and usually only one
      if (!result.contains(relation)) {
        result.add(relation);
      }
    }
    if (ref != null) {
      // GB doesn't use regular relations like everywhere else, so if we are
      // in GB then use a naming convention instead.
      Matcher refMatcher = GREAT_BRITAIN_REF_NETWORK_PATTERN.matcher(ref);
      if (refMatcher.find()) {
        if (greatBritain == null) {
          if (!loggedNoGb.get() && loggedNoGb.compareAndSet(false, true)) {
            LOGGER.warn("No GB polygon for inferring route network types");
          }
        } else {
          try {
            Geometry wayGeometry = element.source().worldGeometry();
            if (greatBritain.intersects(wayGeometry)) {
              Transportation.RouteNetwork networkType =
                "motorway".equals(element.highway()) ? Transportation.RouteNetwork.GB_MOTORWAY :
                  Transportation.RouteNetwork.GB_TRUNK;
              String network = "motorway".equals(element.highway()) ? "omt-gb-motorway" : "omt-gb-trunk";
              result.add(new RouteRelation(refMatcher.group(), network, networkType, (byte) -1,
                null, 0));
            }
          } catch (GeometryException e) {
            e.log(stats, "omt_transportation_name_gb_test",
              "Unable to test highway against GB route network: " + element.source().id());
          }
        }
      }
    }
    Collections.sort(result);
    return result;
  }

  RouteRelation getRouteRelation(Tables.OsmHighwayLinestring element) {
    List<RouteRelation> all = getRouteRelations(element);
    return all.isEmpty() ? null : all.get(0);
  }

  /** The layers road_point, tree and bridge_point of the 3D scene, at zoom 14 (see SceneDetails). */
  @Override
  public void processAllOsm(SourceFeature feature, FeatureCollector features) {
    SceneDetails.process(feature, features);
  }

  @Override
  public void process(Tables.OsmHighwayLinestring element, FeatureCollector features) {
    if (element.isArea()) {
      return;
    }

    RouteRelation routeRelation = getRouteRelation(element);
    RouteNetwork networkType = routeRelation != null ? routeRelation.networkType : null;

    String highway = element.highway();
    String highwayClass = highwayClass(element.highway(), element.publicTransport(), element.construction(),
      element.manMade());
    String service = service(element.service());
    if (highwayClass != null) {
      if (isPierPolygon(element)) {
        return;
      }
      int minzoom = getMinzoom(element, highwayClass);

      if (minzoom > config.maxzoom()) {
        return;
      }

      boolean highwayRamp = isLink(highway);
      Integer rampAboveZ12 = (highwayRamp || element.isRamp()) ? 1 : null;
      Integer rampBelowZ12 = highwayRamp ? 1 : null;

      FeatureCollector.Feature feature = features.line(LAYER_NAME).setBufferPixels(BUFFER_SIZE)
        // main attributes at all zoom levels (used for grouping <= z8)
        .setAttr(Fields.CLASS, highwayClass)
        .setAttr(Fields.SUBCLASS, highwaySubclass(highwayClass, element.publicTransport(), highway))
        .setAttr(Fields.NETWORK, networkType != null ? networkType.name : null)
        // TODO: including brunnel at low zooms leads to some large 300-400+kb z4-7 tiles, instead
        //       we should only set brunnel if the line is above a certain length
        .setAttr(Fields.BRUNNEL, brunnel(element.isBridge(), element.isTunnel(), element.isFord()))
        // z8+
        .setAttrWithMinzoom(Fields.EXPRESSWAY, element.expressway() && !"motorway".equals(highway) ? 1 : null, 8)
        // z9+
        .setAttrWithMinzoom(Fields.LAYER, nullIfLong(element.layer(), 0), 9)
        .setAttrWithMinzoom(Fields.BICYCLE, nullIfEmpty(element.bicycle()), 9)
        .setAttrWithMinzoom(Fields.FOOT, nullIfEmpty(element.foot()), 9)
        .setAttrWithMinzoom(Fields.HORSE, nullIfEmpty(element.horse()), 9)
        .setAttrWithMinzoom(Fields.MTB_SCALE, nullIfEmpty(element.mtbScale()), 9)
        .setAttrWithMinzoom(Fields.ACCESS, access(element.access()), 9)
        .setAttrWithMinzoom(Fields.TOLL, element.toll() ? 1 : null, 9)
        // sometimes z9+, sometimes z12+
        .setAttr(Fields.RAMP, minzoom >= 12 ? rampAboveZ12 :
          ((ZoomFunction<Integer>) z -> z < 9 ? null : z >= 12 ? rampAboveZ12 : rampBelowZ12))
        // z12+
        .setAttrWithMinzoom(Fields.SERVICE, service, 12)
        .setAttrWithMinzoom(Fields.ONEWAY, nullIfInt(element.isOneway(), 0), 12)
        .setAttrWithMinzoom(Fields.SURFACE, surface(element.surface()), 12)
        // z14 only: OSM tags for routing on foot and by bicycle in the myTracks app, which plans
        // hiking and cycling routes from these tiles (difficulty, visibility, surface quality,
        // cycling against a oneway, steepness)
        .setAttrWithMinzoom("sac_scale", nullIfEmpty(element.source().getString("sac_scale")), 14)
        .setAttrWithMinzoom("trail_visibility", nullIfEmpty(element.source().getString("trail_visibility")), 14)
        .setAttrWithMinzoom("tracktype", nullIfEmpty(element.source().getString("tracktype")), 14)
        .setAttrWithMinzoom("smoothness", nullIfEmpty(element.source().getString("smoothness")), 14)
        .setAttrWithMinzoom("oneway_bicycle", nullIfEmpty(element.source().getString("oneway:bicycle")), 14)
        .setAttrWithMinzoom("incline", nullIfEmpty(element.source().getString("incline")), 14)
        // z14 only: what osmDrive's scene needs of a road (see SceneDetails): its width as mapped in
        // meters, its lanes (for a width where none is mapped), its name and number (the street
        // name signs, which transportation_name's merged lines cannot place), and whether it is a
        // building passage, which brunnel calls a tunnel
        .setAttrWithMinzoom("width", SceneDetails.meters(element.source().getString("width")), 14)
        .setAttrWithMinzoom("lanes", SceneDetails.count(element.source().getString("lanes")), 14)
        .setAttrWithMinzoom("name", nullIfEmpty(element.name()), 14)
        .setAttrWithMinzoom("ref", nullIfEmpty(element.ref()), 14)
        .setAttrWithMinzoom("passage", SceneDetails.isPassage(element.source()) ? 1 : null, 14)
        // z14 only: what myTracks Neo needs to draw a road's lanes (change build-small-structures,
        // for a later change on the streets' look): its lanes in each direction, their arrows as
        // mapped, whether it has lane markings at all, and whether it is lit
        .setAttrWithMinzoom("lanes_forward", SceneDetails.count(element.source().getString("lanes:forward")), 14)
        .setAttrWithMinzoom("lanes_backward", SceneDetails.count(element.source().getString("lanes:backward")), 14)
        .setAttrWithMinzoom("turn_lanes", SceneDetails.lanes(element.source().getString("turn:lanes")), 14)
        .setAttrWithMinzoom("turn_lanes_forward", SceneDetails.lanes(element.source().getString("turn:lanes:forward")), 14)
        .setAttrWithMinzoom("turn_lanes_backward", SceneDetails.lanes(element.source().getString("turn:lanes:backward")), 14)
        .setAttrWithMinzoom("lane_markings", SceneDetails.oneOf(element.source().getString("lane_markings"), YES_NO), 14)
        .setAttrWithMinzoom("lit", SceneDetails.lit(element.source().getString("lit")), 14)
        .setMinPixelSize(0) // merge during post-processing, then limit by size
        // Rendering simplifies each way on its own before postProcess merges them; at z14 that
        // too drops a junction's vertex from a way running straight through it (see postProcess)
        .setPixelToleranceAtMaxZoom(0)
        .setSortKey(element.zOrder())
        .setMinZoom(minzoom);

      // z14 only: how the bridge the way runs on is built, for the 3D world's bridges
      if (element.isBridge()) {
        SceneDetails.bridgeDetails(element.source(), feature, false);
      }

      // z14 only: the marked hiking, cycle and mountain bike routes the way belongs to, each as the
      // highest network level among its relations of that kind, so that the myTracks app can
      // prefer them when it plans routes.
      byte[] levels = {-1, -1, -1};
      List<MarkedRoute> markedRoutes = new ArrayList<>();
      for (var member : element.source().relationInfo(MarkedRoute.class)) {
        markedRoutes.add(member.relation());
      }
      // Hiking routes that are also OpenMapTiles route relations carry theirs inside (see
      // preprocessOsmRelation).
      for (var member : element.source().relationInfo(RouteRelation.class)) {
        if (member.relation().marked() != null) {
          markedRoutes.add(member.relation().marked());
        }
      }
      for (MarkedRoute route : markedRoutes) {
        levels[route.kind()] = (byte) Math.max(levels[route.kind()], route.level());
      }
      feature
        .setAttrWithMinzoom("route_hiking", MarkedRoute.levelName(levels[MarkedRoute.HIKING]), 14)
        .setAttrWithMinzoom("route_bicycle", MarkedRoute.levelName(levels[MarkedRoute.BICYCLE]), 14)
        .setAttrWithMinzoom("route_mtb", MarkedRoute.levelName(levels[MarkedRoute.MTB]), 14);

      if (isFootwayOrSteps(highway)) {
        feature
          .setAttr(Fields.LEVEL, Parse.parseLongOrNull(element.source().getTag("level")))
          .setAttr(Fields.INDOOR, element.indoor() ? 1 : null);
      }
    }
  }

  int getMinzoom(Tables.OsmHighwayLinestring element, String highwayClass) {
    List<RouteRelation> routeRelations = getRouteRelations(element);
    int routeRank = 3;
    for (var rel : routeRelations) {
      if (rel.intRank() < routeRank) {
        routeRank = rel.intRank();
      }
    }
    String highway = element.highway();

    int minzoom;
    if ("pier".equals(element.manMade())) {
      minzoom = 13;
    } else if (isResidentialOrUnclassified(highway)) {
      minzoom = 11;
    } else {
      String baseClass = highwayClass.replace("_construction", "");
      minzoom = switch (baseClass) {
        case FieldValues.CLASS_SERVICE -> isDrivewayOrParkingAisle(service(element.service())) ? 14 : 11;
        default -> MINZOOMS.getOrDefault(baseClass, Integer.MAX_VALUE);
      };
    }

    if (isLink(highway)) {
      minzoom = Math.max(minzoom, 9);
    }
    return minzoom;
  }

  private boolean isPierPolygon(Tables.OsmHighwayLinestring element) {
    if ("pier".equals(element.manMade())) {
      try {
        if (element.source().worldGeometry()instanceof LineString lineString && lineString.isClosed()) {
          // ignore this because it's a polygon
          return true;
        }
      } catch (GeometryException e) {
        e.log(stats, "omt_transportation_pier",
          "Unable to decode pier geometry for " + element.source().id());
        return true;
      }
    }
    return false;
  }

  @Override
  public void process(Tables.OsmRailwayLinestring element, FeatureCollector features) {
    String railway = element.railway();
    String clazz = railwayClass(railway);
    if (clazz != null) {
      String service = nullIfEmpty(element.service());
      int minzoom;
      if (service != null) {
        minzoom = 14;
      } else if (FieldValues.SUBCLASS_RAIL.equals(railway)) {
        minzoom = "main".equals(element.usage()) ? 8 : 10;
      } else if (FieldValues.SUBCLASS_NARROW_GAUGE.equals(railway)) {
        minzoom = 10;
      } else if (FieldValues.SUBCLASS_LIGHT_RAIL.equals(railway)) {
        minzoom = 11;
      } else {
        minzoom = 14;
      }
      FeatureCollector.Feature feature = features.line(LAYER_NAME).setBufferPixels(BUFFER_SIZE)
        .setAttr(Fields.CLASS, clazz)
        .setAttr(Fields.SUBCLASS, railway)
        .setAttr(Fields.SERVICE, service(service))
        .setAttr(Fields.ONEWAY, nullIfInt(element.isOneway(), 0))
        .setAttr(Fields.RAMP, element.isRamp() ? 1L : null)
        .setAttrWithMinzoom(Fields.BRUNNEL, brunnel(element.isBridge(), element.isTunnel(), element.isFord()), 10)
        .setAttrWithMinzoom(Fields.LAYER, nullIfLong(element.layer(), 0), 9)
        // z14 only: whether osmDrive's scene draws masts and an overhead wire along the track
        // (contact_line), as mapped: contact_line, rail, yes, no and others.
        .setAttrWithMinzoom("electrified", SceneDetails.text(element.source().getString("electrified")), 14)
        // z14 only: how a monorail is built, as mapped (hanging, rubber_tyres, straddle …), so that
        // the 3D world can hang the Wuppertal Schwebebahn's cars under its girder.
        .setAttrWithMinzoom("monorail", SceneDetails.text(element.source().getString("monorail")), 14)
        .setSortKey(element.zOrder())
        .setMinPixelSize(0) // merge during post-processing, then limit by size
        .setMinZoom(minzoom);
      if (element.isBridge()) {
        SceneDetails.bridgeDetails(element.source(), feature, false);
      }
    }
  }

  @Override
  public void process(Tables.OsmAerialwayLinestring element, FeatureCollector features) {
    features.line(LAYER_NAME).setBufferPixels(BUFFER_SIZE)
      .setAttr(Fields.CLASS, "aerialway")
      .setAttr(Fields.SUBCLASS, element.aerialway())
      .setAttr(Fields.SERVICE, service(element.service()))
      .setAttr(Fields.ONEWAY, nullIfInt(element.isOneway(), 0))
      .setAttr(Fields.RAMP, element.isRamp() ? 1L : null)
      .setAttr(Fields.BRUNNEL, brunnel(element.isBridge(), element.isTunnel(), element.isFord()))
      .setAttr(Fields.LAYER, nullIfLong(element.layer(), 0))
      .setSortKey(element.zOrder())
      .setMinPixelSize(0) // merge during post-processing, then limit by size
      // z14 unsimplified: an aerialway's nodes are its pylons, which stand almost on one straight
      // line and would be dropped; the myTracks app draws its pylons where the line has its points
      .setPixelToleranceAtMaxZoom(0)
      .setMinZoom(12);
  }

  @Override
  public void process(Tables.OsmShipwayLinestring element, FeatureCollector features) {
    features.line(LAYER_NAME).setBufferPixels(BUFFER_SIZE)
      .setAttr(Fields.CLASS, element.shipway()) // "ferry"
      // no subclass
      .setAttr(Fields.SERVICE, service(element.service()))
      .setAttr(Fields.ONEWAY, nullIfInt(element.isOneway(), 0))
      .setAttr(Fields.RAMP, element.isRamp() ? 1L : null)
      .setAttr(Fields.BRUNNEL, brunnel(element.isBridge(), element.isTunnel(), element.isFord()))
      .setAttr(Fields.LAYER, nullIfLong(element.layer(), 0))
      .setSortKey(element.zOrder())
      .setMinPixelSize(0) // merge during post-processing, then limit by size
      .setMinZoom(11);
  }

  @Override
  public void process(Tables.OsmHighwayPolygon element, FeatureCollector features) {
    String manMade = element.manMade();
    if (isBridgeOrPier(manMade) ||
      // only allow closed ways where area=yes, and multipolygons
      // and ignore underground pedestrian areas
      (!element.source().canBeLine() && element.layer() >= 0)) {
      String highwayClass = highwayClass(element.highway(), element.publicTransport(), null, element.manMade());
      if (highwayClass != null) {
        FeatureCollector.Feature feature = features.polygon(LAYER_NAME).setBufferPixels(BUFFER_SIZE)
          .setAttr(Fields.CLASS, highwayClass)
          .setAttr(Fields.SUBCLASS, highwaySubclass(highwayClass, element.publicTransport(), element.highway()))
          .setAttr(Fields.BRUNNEL, brunnel("bridge".equals(manMade), false, false))
          .setAttr(Fields.LAYER, nullIfLong(element.layer(), 0))
          .setSortKey(element.zOrder())
          .setMinZoom(13);
        if ("bridge".equals(manMade)) {
          SceneDetails.bridgeDetails(element.source(), feature, true);
        }
      }
    }
  }

  @Override
  public List<VectorTile.Feature> postProcess(int zoom, List<VectorTile.Feature> items) {
    // No simplification at the highest zoom: simplifying the merged lines drops a junction's
    // vertex from a way that runs straight through it, so the ways meeting there no longer share
    // a point (about 0.4 m off at zoom 14). Routing from the tiles needs those shared points; a
    // bridge or tunnel still shares none with the way it crosses, as in OSM.
    double tolerance = zoom >= config.maxzoomForRendering() ? 0 : config.tolerance(zoom);
    double minLength = coalesce(MIN_LENGTH.apply(zoom), 0).doubleValue();

    // don't merge road segments with oneway tag
    // TODO merge preserving oneway instead ignoring
    int onewayId = 1;
    for (var item : items) {
      var oneway = item.attrs().get(Fields.ONEWAY);
      if (oneway instanceof Number n && ONEWAY_VALUES.contains(n.intValue())) {
        item.attrs().put(LIMIT_MERGE_TAG, onewayId++);
      }
    }

    var merged = FeatureMerge.mergeLineStrings(items, minLength, tolerance, BUFFER_SIZE);

    for (var item : merged) {
      item.attrs().remove(LIMIT_MERGE_TAG);
    }
    return merged;
  }

  enum RouteNetwork {

    US_INTERSTATE("us-interstate"),
    US_HIGHWAY("us-highway"),
    US_STATE("us-state"),
    CA_TRANSCANADA("ca-transcanada"),
    GB_MOTORWAY("gb-motorway"),
    GB_TRUNK("gb-trunk");

    final String name;

    RouteNetwork(String name) {
      this.name = name;
    }
  }

  /**
   * A marked hiking (also {@code route=foot}), cycle or mountain bike route, for routing in the myTracks app: its kind
   * and its network level, 0 when the relation names none.
   */
  record MarkedRoute(byte kind, byte level, @Override long id) implements OsmRelationInfo {
    static final byte HIKING = 0;
    static final byte BICYCLE = 1;
    static final byte MTB = 2;
    private static final String[] LEVEL_NAMES = {"yes", "local", "regional", "national", "international"};

    static MarkedRoute from(OsmElement.Relation relation) {
      byte kind = switch (coalesce(relation.getString("route"), "")) {
        case "hiking", "foot" -> HIKING;
        case "bicycle" -> BICYCLE;
        case "mtb" -> MTB;
        default -> -1;
      };
      if (kind < 0) {
        return null;
      }
      // Mountain bike routes mostly use the cycling levels.
      byte level = switch (coalesce(relation.getString("network"), "")) {
        case "iwn", "icn" -> 4;
        case "nwn", "ncn" -> 3;
        case "rwn", "rcn" -> 2;
        case "lwn", "lcn" -> 1;
        default -> 0;
      };
      return new MarkedRoute(kind, level, relation.id());
    }

    /** The attribute value of a level, or null for none (-1). */
    static String levelName(byte level) {
      return level < 0 ? null : LEVEL_NAMES[level];
    }

    @Override
    public long estimateMemoryUsageBytes() {
      return CLASS_HEADER_BYTES + 2 + MemoryEstimator.estimateSizeLong(id);
    }
  }

  /** Information extracted from route relations to use when processing ways in that relation. */
  record RouteRelation(
    String ref,
    String network,
    RouteNetwork networkType,
    byte rank,
    /** The myTracks marked route of the same relation, or null; see preprocessOsmRelation. */
    MarkedRoute marked,
    @Override long id
  ) implements OsmRelationInfo, Comparable<RouteRelation> {

    @Override
    public long estimateMemoryUsageBytes() {
      return CLASS_HEADER_BYTES +
        MemoryEstimator.estimateSize(rank) +
        POINTER_BYTES + (this.marked == null ? 0 : this.marked.estimateMemoryUsageBytes()) +
        POINTER_BYTES + estimateSize(ref) +
        POINTER_BYTES + estimateSize(network) +
        POINTER_BYTES + // networkType
        MemoryEstimator.estimateSizeLong(id);
    }

    public int intRank() {
      return rank;
    }

    @Override
    public int compareTo(RouteRelation o) {
      return RELATION_ORDERING.compare(this, o);
    }
  }
}
