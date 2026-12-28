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
import static com.onthegomap.planetiler.util.Parse.parseDoubleOrNull;
import static java.util.Map.entry;
import static org.openmaptiles.util.Utils.coalesce;

import com.onthegomap.planetiler.FeatureCollector;
import com.onthegomap.planetiler.FeatureMerge;
import com.onthegomap.planetiler.VectorTile;
import com.onthegomap.planetiler.config.PlanetilerConfig;
import com.onthegomap.planetiler.geo.GeometryException;
import com.onthegomap.planetiler.reader.osm.OsmElement;
import com.onthegomap.planetiler.reader.osm.OsmRelationInfo;
import com.onthegomap.planetiler.stats.Stats;
import com.onthegomap.planetiler.util.MemoryEstimator;
import com.onthegomap.planetiler.util.Translations;
import com.onthegomap.planetiler.util.ZoomFunction;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.openmaptiles.OpenMapTilesProfile;
import org.openmaptiles.generated.OpenMapTilesSchema;
import org.openmaptiles.generated.Tables;

/**
 * Defines the logic for generating map elements for buildings in the {@code building} layer from source features.
 * <p>
 * This class is ported to Java from
 * <a href="https://github.com/openmaptiles/openmaptiles/tree/master/layers/building">OpenMapTiles building sql
 * files</a>.
 */
public class Building implements
  OpenMapTilesSchema.Building,
  Tables.OsmBuildingPolygon.Handler,
  OpenMapTilesProfile.FeaturePostProcessor,
  OpenMapTilesProfile.OsmRelationPreprocessor {

  /*
   * Emit all buildings from OSM data at z14.
   *
   * At z13, emit all buildings at process-time, but then at tile render-time,
   * merge buildings that are overlapping or almost touching into combined
   * buildings so that entire city blocks show up as a single building polygon.
   *
   * THIS IS VERY EXPENSIVE! Merging buildings at z13 adds about 50% to the
   * total map generation time.  To disable it, set building_merge_z13 argument
   * to false.
   */

  /** The values of roof:orientation: the ridge along the building's long side, or across it. */
  private static final Set<String> ROOF_ORIENTATIONS = Set.of("along", "across");

  private static final Map<String, String> MATERIAL_COLORS = Map.ofEntries(
    entry("cement_block", "#6a7880"),
    entry("brick", "#bd8161"),
    entry("plaster", "#dadbdb"),
    entry("wood", "#d48741"),
    entry("concrete", "#d3c2b0"),
    entry("metal", "#b7b1a6"),
    entry("stone", "#b4a995"),
    entry("mud", "#9d8b75"),
    entry("steel", "#b7b1a6"), // same as metal
    entry("glass", "#5a81a0"),
    entry("traditional", "#bd8161"), // same as brick
    entry("masonry", "#bd8161"), // same as brick
    entry("Brick", "#bd8161"), // same as brick
    entry("tin", "#b7b1a6"), // same as metal
    entry("timber_framing", "#b3b0a9"),
    entry("sandstone", "#b4a995"), // same as stone
    entry("clay", "#9d8b75") // same as mud
  );

  /*
   * Heights at z13, for the far ground of myTracks Neo's 3D views: beyond the zoom-14 tiles
   * round the place looked at, a skyline is to stand on, and z13 covers four times their ground
   * with a quarter of their bytes.
   *
   * Only a building that stands out carries a height at z13: render_height, rounded to one of
   * the steps below. Merging at z13 joins only buildings of the same attributes, so every value
   * splits a city block into smaller pieces, of which the small ones are dropped; with the exact
   * height almost nothing would merge. The ordinary buildings below the first step written
   * (Z13_HEIGHTS_FROM) therefore carry none, and merge into blocks as they did. The steps grow
   * by about a half each: from some kilometers away a tenth more or less of a tower's height
   * does not show.
   *
   * Outlines and building parts are both written, each with its own step, and are meant to be
   * drawn from the ground: of 262 outlines with parts in Midtown Manhattan (tile 14/4824/6157),
   * 152 are more than 20 m lower than their parts, many of them mapped without a height, so
   * that the outlines alone lose the skyline. The outline of a building relation carries no
   * step: it has parts by definition, and they give its shape.
   */
  private static final int[] Z13_HEIGHT_STEPS = {16, 25, 40, 60, 90, 130, 180, 250, 350, 500, 700, 1000};

  /** The first step written unless the build is told another (building_z13_heights_from). */
  private static final int Z13_HEIGHTS_FROM = 25;

  /*
   * The smallest polygon kept at z13 among those with a height, by the area of its bounding box
   * in square tile pixels (one pixel is some 13 m in Munich): a church tower or a slender
   * high-rise is far smaller than the 4 square pixels a block of ordinary buildings needs, and
   * is what a skyline is made of.
   */
  private static final double Z13_MIN_AREA_WITH_HEIGHT = 0.1;

  private final boolean mergeZ13Buildings;
  private final int z13HeightsFrom;

  public Building(Translations translations, PlanetilerConfig config, Stats stats) {
    this.mergeZ13Buildings = config.arguments().getBoolean(
      "building_merge_z13",
      "building layer: merge nearby buildings at z13",
      true
    );
    this.z13HeightsFrom = config.arguments().getInteger(
      "building_z13_heights_from",
      "building layer: buildings whose height rounds to this step or a higher one carry it as render_height at z13, in meters; 0 for none",
      Z13_HEIGHTS_FROM
    );
  }

  /**
   * The step a height is rounded to at z13, or null for a building that carries none there: the
   * nearest step by ratio, so that each step stands for heights from about four fifths to five
   * fourths of its own.
   */
  static Integer z13Height(int renderHeight, int from) {
    int[] steps = Z13_HEIGHT_STEPS;
    // The lowest step reaches as far down, by ratio, as it reaches up.
    if (from <= 0 || renderHeight < steps[0] / Math.sqrt((double) steps[1] / steps[0])) {
      return null;
    }
    int step = steps[steps.length - 1];
    for (int i = 0; i + 1 < steps.length; i++) {
      if (renderHeight <= Math.sqrt((double) steps[i] * steps[i + 1])) {
        step = steps[i];
        break;
      }
    }
    return step < from ? null : step;
  }

  /** A building's height as drawn where none is mapped: from its levels, else one low storey. */
  static int renderHeight(Double height, Double levels) {
    return (int) Math.ceil(height != null ? height : levels != null ? (levels * 3.66) : 5);
  }

  /** The height a building starts at, as drawn: as mapped, else from its lowest level, else the ground. */
  static int renderMinHeight(Double minHeight, Double minLevels) {
    return (int) Math.floor(minHeight != null ? minHeight : minLevels != null ? (minLevels * 3.66) : 0);
  }

  @Override
  public List<OsmRelationInfo> preprocessOsmRelation(OsmElement.Relation relation) {
    if (relation.hasTag("type", "building")) {
      return List.of(new BuildingRelationInfo(relation.id()));
    }
    return null;
  }

  @Override
  public void process(Tables.OsmBuildingPolygon element, FeatureCollector features) {
    Boolean hide3d = null;
    var relations = element.source().relationInfo(BuildingRelationInfo.class);
    for (var relation : relations) {
      if ("outline".equals(relation.role())) {
        hide3d = true;
        break;
      }
    }

    String color = element.colour();
    if (color == null && element.material() != null) {
      color = MATERIAL_COLORS.get(element.material());
    }
    if (color != null) {
      color = color.toLowerCase(Locale.ROOT);
    }

    // A lighthouse (see SceneDetails): where no height is mapped, the seamark's height of the
    // structure above the ground stands in, for the height as drawn too.
    var source = element.source();
    boolean isPart = (element.building() == null || element.building().isBlank()) && element.buildingpart() != null;
    String kind = isPart ? element.buildingpart() : element.building();
    boolean isLighthouse = "lighthouse".equals(kind) || SceneDetails.isLighthouse(source);
    Double markHeight = isLighthouse ? SceneDetails.meters(source.getString("seamark:landmark:height")) : null;

    Double height = coalesce(
      parseDoubleOrNull(element.height()),
      parseDoubleOrNull(element.buildingheight()),
      markHeight
    );
    Double minHeight = coalesce(
      parseDoubleOrNull(element.minHeight()),
      parseDoubleOrNull(element.buildingminHeight())
    );
    Double levels = coalesce(
      parseDoubleOrNull(element.levels()),
      parseDoubleOrNull(element.buildinglevels())
    );
    Double minLevels = coalesce(
      parseDoubleOrNull(element.minLevel()),
      parseDoubleOrNull(element.buildingminLevel())
    );

    int renderHeight = renderHeight(height, levels);
    int renderMinHeight = renderMinHeight(minHeight, minLevels);

    if (renderHeight < 3660 && renderMinHeight < 3660) {
      // z13: the step of a building that stands out, none for an ordinary one and for the
      // outline of a building relation (see Z13_HEIGHT_STEPS); z14: the height itself.
      // None either for a landmark that myTracks Neo draws from its own model there (see
      // SceneDetails), round which a block of its height would stand.
      String landmark = SceneDetails.landmark(source);
      Integer z13Height = hide3d != null || SceneDetails.isModelledLandmark(landmark) ? null :
        z13Height(renderHeight, z13HeightsFrom);
      var feature = features.polygon(LAYER_NAME).setBufferPixels(BUFFER_SIZE)
        .setMinZoom(13)
        .setMinPixelSize(2)
        .setAttr(Fields.RENDER_HEIGHT, (ZoomFunction<Integer>) zoom -> zoom >= 14 ? Integer.valueOf(renderHeight) : z13Height)
        .setAttrWithMinzoom(Fields.RENDER_MIN_HEIGHT, renderMinHeight, 14)
        .setAttrWithMinzoom(Fields.COLOUR, color, 14)
        .setAttrWithMinzoom(Fields.HIDE_3D, hide3d, 14)
        .setSortKey(renderHeight);

      // z14 only: what osmDrive's scene needs to draw a building as mapped (see SceneDetails):
      // its kind (the value of building or building:part, none for "yes"), whether it is a part,
      // its height and lowest point as mapped (render_height is an estimate where none is), its
      // levels, its roof's shape, height and colour, and its roof's direction, orientation and
      // material and its shape.
      String kindWritten = "yes".equals(kind) ? null : SceneDetails.text(kind);
      // An airport's terminal mapped without a building value of its own (aeroway=terminal on a
      // building=yes, or with no building tag at all) is told by nothing else: myTracks Neo draws
      // a terminal with glass fronts by this kind. A value of its own stays.
      if (kindWritten == null && "terminal".equals(source.getString("aeroway"))) {
        kindWritten = "terminal";
      }
      // Nor does a hut say more than yes that is a substation, a shelter, a silo, a tank or a ruin
      // by another tag: myTracks Neo builds each as what it is.
      if (kindWritten == null) {
        kindWritten = SceneDetails.kindByOtherTags(source);
      }
      feature
        .setAttrWithMinzoom("kind", kindWritten, 14)
        .setAttrWithMinzoom("part", isPart ? 1 : null, 14)
        // A roof on posts, whatever its kind: the light constructions of the French cadastre.
        .setAttrWithMinzoom("wall", source.hasTag("wall", "no") ? 0 : null, 14)
        .setAttrWithMinzoom("landmark", landmark, 14)
        .setAttrWithMinzoom("ship_type", SceneDetails.shipType(source), 14)
        .setAttrWithMinzoom("height", coalesce(SceneDetails.meters(source.getString("height")),
          SceneDetails.meters(source.getString("building:height")), markHeight), 14)
        .setAttrWithMinzoom("min_height", coalesce(SceneDetails.meters(source.getString("min_height")),
          SceneDetails.meters(source.getString("building:min_height"))), 14)
        .setAttrWithMinzoom("levels", SceneDetails.plainNumber(source.getString("building:levels")), 14)
        .setAttrWithMinzoom("min_level", SceneDetails.plainNumber(source.getString("building:min_level")), 14)
        .setAttrWithMinzoom("roof_shape", SceneDetails.text(source.getString("roof:shape")), 14)
        .setAttrWithMinzoom("roof_height", SceneDetails.meters(source.getString("roof:height")), 14)
        .setAttrWithMinzoom("roof_levels", SceneDetails.plainNumber(source.getString("roof:levels")), 14)
        .setAttrWithMinzoom("roof_colour", SceneDetails.text(source.getString("roof:colour")), 14)
        // How the mapped shape is laid (myTracks Neo's shape-buildings-as-mapped): which way a
        // skillion roof falls, whether a ridge runs across, a ball, and what the roof is made of.
        .setAttrWithMinzoom("roof_direction", SceneDetails.degrees(source.getString("roof:direction")), 14)
        .setAttrWithMinzoom("roof_orientation",
          SceneDetails.oneOf(source.getString("roof:orientation"), ROOF_ORIENTATIONS), 14)
        .setAttrWithMinzoom("shape", SceneDetails.text(source.getString("building:shape")), 14)
        .setAttrWithMinzoom("roof_material", SceneDetails.text(source.getString("roof:material")), 14);
      if (isLighthouse) {
        SceneDetails.lighthouseMarks(source, feature);
      }
      if (mergeZ13Buildings) {
        feature
          .setMinPixelSize(0.1)
          .setPixelTolerance(0.25);
      }
    }
  }

  @Override
  public List<VectorTile.Feature> postProcess(int zoom,
    List<VectorTile.Feature> items) throws GeometryException {
    if (mergeZ13Buildings && zoom == 13) {
      // The buildings with a height apart from the ordinary ones: they are kept however small
      // (see Z13_MIN_AREA_WITH_HEIGHT), and merge among those of their own step only.
      List<VectorTile.Feature> ordinary = new ArrayList<>(items.size());
      List<VectorTile.Feature> standingOut = new ArrayList<>();
      for (var item : items) {
        (item.attrs().containsKey(Fields.RENDER_HEIGHT) ? standingOut : ordinary).add(item);
      }
      List<VectorTile.Feature> result = new ArrayList<>(
        FeatureMerge.mergeNearbyPolygons(ordinary, 4, 4, 0.5, 0.5));
      result.addAll(FeatureMerge.mergeNearbyPolygons(standingOut,
        Z13_MIN_AREA_WITH_HEIGHT, Z13_MIN_AREA_WITH_HEIGHT, 0.5, 0.5));
      return result;
    }
    // reduces the size of some heavy z14 tiles with many small buildings by 60% or more
    return FeatureMerge.mergeMultiPolygon(items);
  }

  private record BuildingRelationInfo(long id) implements OsmRelationInfo {

    @Override
    public long estimateMemoryUsageBytes() {
      return CLASS_HEADER_BYTES + MemoryEstimator.estimateSizeLong(id);
    }
  }
}
