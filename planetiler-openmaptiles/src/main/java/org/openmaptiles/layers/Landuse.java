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

import static org.openmaptiles.util.Utils.coalesce;
import static org.openmaptiles.util.Utils.nullIfEmpty;

import com.onthegomap.planetiler.FeatureCollector;
import com.onthegomap.planetiler.FeatureMerge;
import com.onthegomap.planetiler.VectorTile;
import com.onthegomap.planetiler.config.PlanetilerConfig;
import com.onthegomap.planetiler.geo.GeometryException;
import com.onthegomap.planetiler.reader.SourceFeature;
import com.onthegomap.planetiler.stats.Stats;
import com.onthegomap.planetiler.util.Parse;
import com.onthegomap.planetiler.util.Translations;
import com.onthegomap.planetiler.util.ZoomFunction;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.openmaptiles.OpenMapTilesProfile;
import org.openmaptiles.generated.OpenMapTilesSchema;
import org.openmaptiles.generated.Tables;

/**
 * Defines the logic for generating map elements for man-made land use polygons like cemeteries, zoos, and hospitals in
 * the {@code landuse} layer from source features.
 * <p>
 * This class is ported to Java from
 * <a href="https://github.com/openmaptiles/openmaptiles/tree/master/layers/landuse">OpenMapTiles landuse sql files</a>.
 * <p>
 * Copied from Planetiler v0.7.0 and extended with a pitch's and a track's {@code sport} and
 * {@code surface} at zoom 14 for osmDrive, and with the areas of car parks and farmyards at zoom 14
 * and of solar parks from zoom 12 on for myTracks Neo's 3D world.
 */
public class Landuse implements
  OpenMapTilesSchema.Landuse,
  OpenMapTilesProfile.NaturalEarthProcessor,
  OpenMapTilesProfile.FeaturePostProcessor,
  OpenMapTilesProfile.OsmAllProcessor,
  Tables.OsmLandusePolygon.Handler {

  private static final ZoomFunction<Number> MIN_PIXEL_SIZE_THRESHOLDS = ZoomFunction.fromMaxZoomThresholds(Map.of(
    13, 4,
    7, 2,
    6, 1
  ));
  private static final Set<String> Z6_CLASSES = Set.of(
    FieldValues.CLASS_RESIDENTIAL,
    FieldValues.CLASS_SUBURB,
    FieldValues.CLASS_QUARTER,
    FieldValues.CLASS_NEIGHBOURHOOD
  );

  /** The classes that carry a sport and a surface at zoom 14: pitches and running tracks. */
  private static final Set<String> SPORT_CLASSES = Set.of("pitch", "track");

  /** The class of a car park's area, which no map style draws. */
  private static final String CLASS_PARKING = "parking";

  /** The class of a farmyard's area, which no map style draws. */
  private static final String CLASS_FARMYARD = "farmyard";

  /** The class of a solar park's area, which no map style draws. */
  private static final String CLASS_SOLAR = "solar";

  /** Solar generators mapped by themselves count as a solar park from this size on, in square meters. */
  private static final double SOLAR_PARK_AREA = 2_000;

  public Landuse(Translations translations, PlanetilerConfig config, Stats stats) {}

  @Override
  public void processNaturalEarth(String table, SourceFeature feature, FeatureCollector features) {
    if ("ne_50m_urban_areas".equals(table)) {
      Double scalerank = Parse.parseDoubleOrNull(feature.getTag("scalerank"));
      if (scalerank != null && scalerank <= 2) {
        features.polygon(LAYER_NAME).setBufferPixels(BUFFER_SIZE)
          .setAttr(Fields.CLASS, FieldValues.CLASS_RESIDENTIAL)
          .setZoomRange(4, 5);
      }
    }
  }

  @Override
  public void process(Tables.OsmLandusePolygon element, FeatureCollector features) {
    String clazz = coalesce(
      nullIfEmpty(element.landuse()),
      nullIfEmpty(element.amenity()),
      nullIfEmpty(element.leisure()),
      nullIfEmpty(element.tourism()),
      nullIfEmpty(element.place()),
      nullIfEmpty(element.waterway())
    );
    if (clazz != null) {
      if ("grave_yard".equals(clazz)) {
        clazz = FieldValues.CLASS_CEMETERY;
      }
      var feature = features.polygon(LAYER_NAME).setBufferPixels(BUFFER_SIZE)
        .setAttr(Fields.CLASS, clazz)
        .setMinZoom(Z6_CLASSES.contains(clazz) ? 6 : 9);
      if (FieldValues.CLASS_RESIDENTIAL.equals(clazz)) {
        feature
          .setMinPixelSize(0.1)
          .setPixelTolerance(0.25);
      } else {
        feature
          .setMinPixelSizeOverrides(MIN_PIXEL_SIZE_THRESHOLDS);
      }
      // z14 only: what osmDrive's scene needs to draw a sports ground as mapped (see SceneDetails):
      // the sport, whose lines and goals it gets, and the surface, whose colour it gets. The poi
      // layer's point of a pitch carries the sport too, but not the surface, and not every area has
      // one inside it.
      if (SPORT_CLASSES.contains(clazz)) {
        var source = element.source();
        feature
          .setAttrWithMinzoom("sport", SceneDetails.text(source.getString("sport")), 14)
          .setAttrWithMinzoom("surface", SceneDetails.text(source.getString("surface")), 14);
      }
    }
  }

  /**
   * The areas of car parks ({@code amenity=parking}), at zoom 14, which the schema's landuse table
   * does not read: myTracks Neo draws a car park on the surface with its bays and parked cars in its
   * 3D world (change {@code build-cemeteries-and-car-parks}). The area is of class {@code parking}
   * with its {@code parking} value as mapped ({@code surface}, {@code multi-storey},
   * {@code underground}, {@code rooftop} …), by which the app leaves out the car parks that do not
   * lie on the ground. The poi layer keeps the car park's point, which carries no extent. No map
   * style draws the class, so the 2D map stays as it is.
   * <p>
   * And the areas of farmyards ({@code landuse=farmyard}), at zoom 14, which that table does not read
   * either: by them myTracks Neo tells a barn from a house where the building says only {@code yes}
   * (change {@code build-rural-buildings}).
   */
  @Override
  public void processAllOsm(SourceFeature feature, FeatureCollector features) {
    if (isSolarPark(feature)) {
      features.polygon(LAYER_NAME).setBufferPixels(BUFFER_SIZE)
        .setAttr(Fields.CLASS, CLASS_SOLAR)
        .setMinZoom(12)
        .setMinPixelSizeOverrides(MIN_PIXEL_SIZE_THRESHOLDS);
      return;
    }
    if (feature.hasTag("landuse", "farmyard") && !feature.isPoint() && feature.canBePolygon()) {
      features.polygon(LAYER_NAME).setBufferPixels(BUFFER_SIZE)
        .setAttr(Fields.CLASS, CLASS_FARMYARD)
        .setMinZoom(14)
        .setMinPixelSizeOverrides(MIN_PIXEL_SIZE_THRESHOLDS);
      return;
    }
    if (!feature.hasTag("amenity", "parking") || feature.isPoint() || !feature.canBePolygon()) {
      return;
    }
    features.polygon(LAYER_NAME).setBufferPixels(BUFFER_SIZE)
      .setAttr(Fields.CLASS, CLASS_PARKING)
      .setAttr("parking", SceneDetails.text(feature.getString("parking")))
      .setMinZoom(14)
      .setMinPixelSizeOverrides(MIN_PIXEL_SIZE_THRESHOLDS);
  }

  /**
   * Whether an area is a solar park, which myTracks Neo's 3D world fills with rows of modules
   * (change {@code build-tall-landmarks}): a plant ({@code power=plant},
   * {@code plant:source=solar}), or a large solar generator by itself. Not on a roof, as far as the
   * tags tell: many generators on roofs do not say so, and the app leaves out those that lie on
   * buildings. A generator within a plant is written beside it, which covers the same ground.
   * Nor modules over a car park, which stays a car park.
   */
  private static boolean isSolarPark(SourceFeature feature) {
    if (feature.isPoint() || !feature.canBePolygon()) {
      return false;
    }
    boolean isPlant = feature.hasTag("power", "plant") && feature.hasTag("plant:source", "solar");
    boolean isGenerator = feature.hasTag("power", "generator") && feature.hasTag("generator:source", "solar");
    if (!isPlant && !isGenerator || feature.hasTag("building") || feature.hasTag("building:part") ||
      feature.hasTag("location", "roof", "rooftop") || feature.hasTag("amenity", "parking")) {
      return false;
    }
    if (isPlant) {
      return true;
    }
    Double area = SceneDetails.squareMeters(feature);
    return area != null && area >= SOLAR_PARK_AREA;
  }

  @Override
  public List<VectorTile.Feature> postProcess(int zoom,
    List<VectorTile.Feature> items) throws GeometryException {
    List<VectorTile.Feature> toMerge = new ArrayList<>();
    List<VectorTile.Feature> result = new ArrayList<>();
    for (var item : items) {
      if (FieldValues.CLASS_RESIDENTIAL.equals(item.attrs().get(Fields.CLASS))) {
        toMerge.add(item);
      } else {
        result.add(item);
      }
    }
    var merged = zoom <= 12 ?
      FeatureMerge.mergeNearbyPolygons(toMerge, 1, 1, 0.1, 0.1) :
      // reduces size of some heavy z13-14 tiles with lots of small polygons
      FeatureMerge.mergeMultiPolygon(toMerge);
    result.addAll(merged);
    return result;
  }
}
