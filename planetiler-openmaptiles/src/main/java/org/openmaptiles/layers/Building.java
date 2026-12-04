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
  private final boolean mergeZ13Buildings;

  public Building(Translations translations, PlanetilerConfig config, Stats stats) {
    this.mergeZ13Buildings = config.arguments().getBoolean(
      "building_merge_z13",
      "building layer: merge nearby buildings at z13",
      true
    );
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

    Double height = coalesce(
      parseDoubleOrNull(element.height()),
      parseDoubleOrNull(element.buildingheight())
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

    int renderHeight = (int) Math.ceil(height != null ? height : levels != null ? (levels * 3.66) : 5);
    int renderMinHeight = (int) Math.floor(minHeight != null ? minHeight : minLevels != null ? (minLevels * 3.66) : 0);

    if (renderHeight < 3660 && renderMinHeight < 3660) {
      var feature = features.polygon(LAYER_NAME).setBufferPixels(BUFFER_SIZE)
        .setMinZoom(13)
        .setMinPixelSize(2)
        .setAttrWithMinzoom(Fields.RENDER_HEIGHT, renderHeight, 14)
        .setAttrWithMinzoom(Fields.RENDER_MIN_HEIGHT, renderMinHeight, 14)
        .setAttrWithMinzoom(Fields.COLOUR, color, 14)
        .setAttrWithMinzoom(Fields.HIDE_3D, hide3d, 14)
        .setSortKey(renderHeight);

      // z14 only: what osmDrive's scene needs to draw a building as mapped (see SceneDetails):
      // its kind (the value of building or building:part, none for "yes"), whether it is a part,
      // its height and lowest point as mapped (render_height is an estimate where none is), its
      // levels, its roof's shape, height and colour, and its roof's direction, orientation and
      // material and its shape.
      var source = element.source();
      boolean isPart = (element.building() == null || element.building().isBlank()) && element.buildingpart() != null;
      String kind = isPart ? element.buildingpart() : element.building();
      feature
        .setAttrWithMinzoom("kind", "yes".equals(kind) ? null : SceneDetails.text(kind), 14)
        .setAttrWithMinzoom("part", isPart ? 1 : null, 14)
        .setAttrWithMinzoom("height", coalesce(SceneDetails.meters(source.getString("height")),
          SceneDetails.meters(source.getString("building:height"))), 14)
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
    return (mergeZ13Buildings && zoom == 13) ?
      FeatureMerge.mergeNearbyPolygons(items, 4, 4, 0.5, 0.5) :
      // reduces the size of some heavy z14 tiles with many small buildings by 60% or more
      FeatureMerge.mergeMultiPolygon(items);
  }

  private record BuildingRelationInfo(long id) implements OsmRelationInfo {

    @Override
    public long estimateMemoryUsageBytes() {
      return CLASS_HEADER_BYTES + MemoryEstimator.estimateSizeLong(id);
    }
  }
}
