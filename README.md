# Tilemaker Configs

This repository contains configurations to generate OSM `mbtiles` using `tilemaker`.

The configuration in the [routes](./routes/) folder extracts all kinds of _routes_, such as _buses_, _trams_ and _bicycle routes_, from an OSM extracts and makes it available as `mbtiles` file.

The [pistes](./pistes/) folder contains a configuration for ski pistes.

## Prerequisites

* [osmconvert](https://wiki.openstreetmap.org/wiki/Osmconvert)
* [osmfilter](https://wiki.openstreetmap.org/wiki/Osmfilter)
* [tilemaker](https://tilemaker.org) >= 2.1

## Preparation

To process a complete planet file on a machine with not too much memory the full plant file has to be filtered first using `osmfilter`. Therefore the file has to be provided as `o5m` file. To convert an `osm.pbf` to an `o5m` file you can use `osmconvert`:

```sh
osmconvert planet.osm.pbf -o=planet.o5m
```

Or using the provided container image:
```sh
docker run -v /data/sources:/data/sources mytracks/tilemaker osmconvert /data/sources/planet.osm.pbf -o=/data/sources/planet.o5m
```

## OpenMapTiles with Planetiler

`planetiler-openmaptiles/` holds layers of the OpenMapTiles profile that replace Planetiler's own
when the container image is built (see the `Dockerfile`). `Transportation.java` is adapted for
route planning on foot and by bicycle in the myTracks app, which reads the `transportation` layer
at zoom 14:

* **No simplification at zoom 14.** Simplifying dropped a junction's vertex from a way running
  straight through it, so that the ways meeting there no longer shared a point. Planetiler
  simplifies twice, each way when it renders the tile and the merged lines in `postProcess`; both
  are off at zoom 14 for roads and paths.
  Bridges and tunnels still share no point with the ways they cross, as in OSM.
* **More tags at zoom 14:** `sac_scale`, `trail_visibility`, `tracktype`, `smoothness`,
  `oneway_bicycle` (from `oneway:bicycle`) and `incline`.
* **Marked routes at zoom 14:** `route_hiking` (from `route=hiking` and `route=foot` relations),
  `route_bicycle` (`route=bicycle`) and `route_mtb` (`route=mtb`), each the highest network level
  among the way's relations of that kind: `international`, `national`, `regional`, `local`
  (from `iwn`/`icn` … `lwn`/`lcn`), or `yes` without a known level. Routes without a `ref` are
  included. The app prefers only routes with a level, and the `routes` tile set shows exactly those
  as cycle routes on the map (see its README).
  Planetiler keeps only one relation info per relation id (the last one a profile returns), so a
  hiking relation that OpenMapTiles also turns into a `RouteRelation` (one with a `network`,
  `osmc:symbol` or `colour`) carries its marked route inside that `RouteRelation`; returned on its
  own, it was replaced, and such hiking routes had no `route_hiking`.

`Poi.java` adds the details the myTracks app shows on a place's card, offline:

* **Place details at zoom 14:** `opening_hours`, `phone` (else `contact:phone`), `website` (else
  `contact:website`), `wheelchair`, `cuisine`, `operator`, `seasonal`, `drinking_water`,
  `shelter_type` and `fee` as the data has them, trimmed and cut at 255 characters, and `beds` and
  `capacity` as numbers. Only zoom 14 carries them, the zoom the app's place index reads; a POI
  without a tag carries nothing for it.

`Building.java` and `Landuse.java` (the OpenMapTiles layers of Planetiler v0.7.0),
`Transportation.java` and `SceneDetails.java` add at zoom 14 what osmDrive's kart game and flyover need to draw a place's
world from these tiles, so that myTracks Neo, which takes them in, needs no tile set of its own for
them. The values follow those of the former `drive` tile set, which tilemaker built for osmDrive and
which these layers replace:

* **Buildings at zoom 14:** `kind` (the value of `building`, or of `building:part` for a part; none
  for `yes`), `part` (1 for a `building:part`), `height` and `min_height` as mapped in meters (else
  `building:height`, `building:min_height`; `render_height` is an estimate where none is mapped),
  `levels` and `min_level` (from `building:levels`, `building:min_level`), `roof_shape`,
  `roof_height` (meters), `roof_levels` and `roof_colour`. Lengths in feet are converted. How the
  mapped shape is laid, for landmarks mapped in parts (myTracks Neo's `shape-buildings-as-mapped`):
  `roof_direction` (degrees from north clockwise, whole; `roof:direction` given as one of the
  sixteen compass points `N` … `NNW` is converted, anything else left out), `roof_orientation`
  (`along` or `across` only), `shape` (the value of `building:shape`, such as `sphere`) and
  `roof_material`. Each only where mapped. A terminal of an airport mapped without a value of its
  own (`aeroway=terminal` on a `building=yes` or a `building:part=yes`, or with no building tag)
  has the `kind` `terminal`, by which myTracks Neo tells it; a value of its own
  (`transportation`) stays. So has a building or part of value `yes` that is something by another tag
  (myTracks Neo's `build-rural-buildings`): `shelter` (`amenity=shelter`), `silo`, `storage_tank` or
  `bunker_silo` (`man_made`), `slurry_tank` (a `storage_tank` with `content` = `slurry` or `manure`),
  `substation` (`power=substation`) or `ruins` (`ruins=yes`, `historic=ruins`), the first of these.
  `wall` = 0 marks a building without walls (`wall=no`), as the French cadastre's light constructions.
* **Lighthouses at zoom 14** (myTracks Neo's `build-lighthouses`): a building or part that is a
  lighthouse (`man_made=lighthouse`, `tower:type=lighthouse`, or the value `lighthouse`) carries
  `lighthouse` = 1, `mark_colour` (`seamark:landmark:colour` as mapped, lower case, a list joined
  by `;` such as `red;white`) and `mark_pattern` (`seamark:landmark:colour_pattern`, one of
  `horizontal`, `vertical`, `diagonal`, `squared`, `stripes`, `border`, `cross`, `saltire`).
  Where no height is mapped, `seamark:landmark:height` (the structure's height above the ground)
  stands in, for `height` and `render_height`. A lighthouse mapped without a building
  (`man_made=lighthouse` and neither `building` nor `building:part`) is written into the
  `building` layer too: a node as a **point**, an area as a polygon with `render_height` and
  `render_min_height`, both with `lighthouse`, `height`, `colour` (`building:colour`, else
  `colour`), `mark_colour` and `mark_pattern`. Two thirds of the lighthouses on the German coasts
  are nodes alone, the lights on mole heads among them. A `fill` layer of a map style draws no
  points, so the 2D map does not change.
* **Roads at zoom 14:** `width` in meters as mapped, `lanes` (a whole count), `name` and `ref`
  (each way's own, which the merged lines of `transportation_name` cannot place on a street), and
  `passage` = 1 for a building passage (`tunnel=building_passage`) or a covered way (`covered` =
  `yes`, `arcade`, `colonnade`), which `brunnel` calls a tunnel.
* **Railways at zoom 14:** `electrified` as mapped (`contact_line`, `rail`, `no` …), so that a
  track can get masts and an overhead wire; and `monorail` as mapped (`hanging` for the Wuppertal
  Schwebebahn, the Düsseldorf SkyTrain and the Dortmund H-Bahn, `rubber_tyres` for Frankfurt's
  SkyLine …), so that a suspended railway's cars can hang under its girder.
* **Bridges at zoom 14** (myTracks Neo's `hang-bridges-on-their-cables`): an outline (class
  `bridge`) and the roads, paths and railways on a bridge carry, each only where mapped,
  `bridge_structure` (`suspension`, `cable-stayed`, `arch`, `truss`, `humpback` or `beam`, from
  `bridge:structure`, else from `bridge`, where older mapping has it; of several values the first
  known one, `beam` only where no other is), `bridge_kind` (`covered`, `viaduct` or `aqueduct`, from
  `bridge`; not from `covered=yes`, which the lower of two decks carries too) and `bridge_material`
  (`stone`, `brick`, `concrete`, `metal` or `wood`, from an outline's `material`, else from
  `bridge:material`; sandstone counts as stone, steel as metal and so on). An outline of a bridge
  mapped without the one or the other carries nothing for it, even where its road does.
  With `bridge_point` below the roads, buildings and trees of Munich (90 tiles at zoom 14) grow by
  0.05 %; of the 1,594 outlines and ways of bridges there 331 carry a structure.
* **Sports grounds at zoom 14:** `sport` and `surface` as mapped on the `landuse` areas of class
  `pitch` and `track`, so that a pitch can get its sport's lines and goals and its surface's colour
  (`soccer` on `grass`, `tennis` on `clay`, an `athletics` track on `tartan`). The `poi` layer's
  point of a pitch carries the sport as its `subclass`, but no surface, and not every area has a
  point inside it. In the north of Munich (11.45–11.65° E, 48.08–48.20° N) 97 % of 1,902 pitch
  areas at zoom 14 carry a sport and 70 % a surface.
* **Car parks at zoom 14:** the areas of `amenity=parking` (closed ways and multipolygons) in the
  `landuse` layer as class `parking`, with `parking` as mapped (`surface`, `multi-storey`,
  `underground`, `rooftop`, `street_side` …), so that myTracks Neo can draw a car park on the
  surface with its bays and parked cars and leave out those under the ground or on a roof. The
  schema's landuse table does not read car parks, and the `poi` layer keeps only their point. No
  map style draws the class, so the 2D map does not change.
* **Farmyards at zoom 14** (myTracks Neo's `build-rural-buildings`): the areas of `landuse=farmyard` in
  the `landuse` layer as class `farmyard`, by which the app takes an unnamed building for a barn. The
  schema's landuse table does not read them, and no map style draws the class.
* **Solar parks from zoom 12 on** (myTracks Neo's `build-tall-landmarks`): the areas of solar plants
  (`power=plant` with `plant:source=solar`) and of solar generators of 2,000 m² or more mapped by
  themselves, in the `landuse` layer as class `solar`. Not those with a building tag, with
  `location=roof` or `rooftop`, or over a car park (`amenity=parking`). Many generators on roofs do
  not say so and are among them: whoever draws the areas leaves out those that lie on buildings. A
  generator within a plant is written beside it. No map style draws the class.
* **`road_point` at zoom 14:** traffic signals (`kind` = `signals`) and crossings (`kind` =
  `crossing`, with the node's `crossing`), the nodes osmDrive draws as traffic lights and zebra
  stripes; and crossings of a railway, by a road (`kind` = `level_crossing`, from
  `railway=level_crossing`) or by a path (`kind` = `rail_crossing`, from `railway=crossing`), with
  `barrier` (`crossing:barrier`: `no`, `half`, `double_half`, `full` …) and `light`
  (`crossing:light`). In greater Munich (11.30–11.80° E, 47.95–48.30° N) there are 346 and 189 of
  them, and `electrified` is set on 95 % of 1,270 railway lines at zoom 14.
* **`bridge_point` at zoom 14:** the mapped supports of bridges (`bridge:support`; an area or a line
  as its center), with `kind` = `pylon` or `pier` (pillars and the piers of swing and lift bridges
  among them) and `height` in meters; and the room ships have under a bridge, with `kind` =
  `clearance` and `clearance` in meters above the water (`seamark:bridge:clearance_height`, else
  `seamark:bridge:clearance_height_closed` of a movable bridge), mostly a node on the waterway under
  the bridge: 51 m under the Köhlbrandbrücke, 55 m under the Øresund bridge. It counts from the water
  level of the ships' maps, which on a river is a high one.
* **`landmark_point` at zooms 13 and 14** (myTracks Neo's `build-tall-landmarks`): the structures seen
  from far away, an area as its center. `kind` is `wind_turbine` (`power=generator` with
  `generator:source=wind`), `chimney`, `cooling_tower` (also `tower:type=cooling`), `water_tower` or
  `communications_tower` (also `man_made=tower` with `tower:type=communication`), from `man_made`,
  else `building` or `building:part`; and (myTracks Neo's `build-towers-and-masts`) `mast`
  (`man_made=mast` with `tower:type=communication`, or without a type and with `communication:*=yes`
  or `telecom`; not lamps, flagpoles and masts that say nothing) or `observation_tower`
  (`man_made=tower` with `tower:type=observation`, or a `watchtower` that is a `tourism=viewpoint`). Each only where mapped: `height` (else `building:height`, else
  `seamark:landmark:height`), `material` (else `building:material`, else a `tower:construction` of `wood`,
  `stone`, `brick` or `steel`) and `colour` (else `building:colour`, else
  `seamark:landmark:colour`; a list joined by `;`), lower case; of a wind turbine `hub_height`,
  `rotor_diameter`, `power` in kW, `model` and `axis` = `vertical`; of the others `width`
  (`diameter`, else `width`, else an area's as the circle of its size); of a communications tower, a
  mast and an observation tower `construction` (`tower:construction`: `lattice`, also for
  `lattice_steel`, `freestanding`, `guyed_lattice`, `guyed_tube`, `monopole`, `concrete` or `concealed`,
  anything else left out). A turbine's `height` is meant
  to be the blade's tip, but often is the hub's. At zoom 13 all wind turbines, and the others with a
  mapped height of 40 m or more, with the same attributes as at zoom 14.
  A building or part that is one of them carries `landmark` = its kind at zoom 14. A wind turbine, a
  chimney or a cooling tower among them carries no height at zoom 13 (below), since myTracks Neo draws
  it from the point there.
  In the region of Detmold (extract of 2026-12-22) there are 1,163 wind turbines, at most 36 in a
  tile, 102 chimneys, 4 cooling towers, 19 water towers, 262 communications towers and 122 solar
  parks, as many as in the extract. Gzipped, zoom 12 grows by 0.1 %, zoom 13 by 0.3 % and zoom 14 by
  0.1 % (transportation, building and landuse layers).
  At zoom 14 the layer also holds the small structures of the countryside that are mapped without a
  building (`build-rural-buildings`), with `height` and `width`: `substation` (`power=substation` without
  a `substation` value or with `minor_distribution`; those of the grid are fenced grounds), `silo`,
  `storage_tank`, `slurry_tank` and `hunting_stand` (`amenity=hunting_stand`). They are here and not in
  the `poi` layer because the 2D map draws icons for that one.
  In the same region (2026-12-23) there are 349 masts, 44 observation towers, 2,835 substations, 3,913
  hunting stands, 379 silos, 521 storage and 134 slurry tanks as points, 10,809 farmyards, and some 3,000
  buildings of value `yes` that got a `kind`, as in the extract. Zoom 14 grows by 2.1 %
  (the same three layers), zoom 13 by 0.03 %; no other feature changes.
* **Windmills in `landmark_point` at zoom 14** (myTracks Neo's `build-windmills`): `kind` = `windmill` for `man_made=windmill`, else
  for the value `windmill` of `building` or `building:part`, with `height`, `width`, `material` and `colour` as the others and, each only
  where known, `mill_type` (`windmill:type`: `post`, `smock`, `tower` or `tjasker`, also from the Dutch and German names), `outline` (an area's
  shape, which tells the type where the map does not: `round`, `octagon` or `square`, else `other`, as of a mill mapped with its
  house), `sails` = 1 or 0 (`windmill:vanes`), `disused` = 1 (`disused` or `windmill:disused`) and `ruins` = 1 (`ruins=yes`,
  `historic=ruins`, `building=ruins`). A building that is one carries `landmark` = `windmill`. Never at zoom 13: a mapped height of 40 m or
  more is mostly one above the sea. In South Holland (extract of 2026-12-25) there are 255,
  in the region of Detmold 66, as in the extracts.
* **`crane` at zooms 13 and 14** (myTracks Neo's `build-port-cranes`): the cranes of ports and works (`man_made=crane`) as points,
  `kind` = `crane`, an area as its center. Each only where mapped: `type` (`crane:type`: `gantry`, `portal`, `floor`, `tower` or
  `lift`), `category` (`seamark:crane:category`: `container`, `travelling`, `sheerlegs` or `a-frame`), `height` (else `crane:height`) and
  `radius` (`crane:maxradius`) in meters, `colour`. An area is a crane's foot or, in most ports, the strip or the storage block its cranes travel over; it
  carries its smallest box: `length` and `width` in meters, `direction` (of the longer side, degrees from north clockwise, below 180) and
  `fill`, the share of the box it fills. The box, since a tile's border would cut the area itself. And the rails they travel on as lines, `kind` = `rail`:
  `man_made=crane_rail`, or an open way of `man_made=crane`. At zoom 13 the rails and the cranes of type `gantry` or `portal` or of
  category `container`, whose heights are hardly ever mapped. In Hamburg there are 180 cranes, in South Holland with Rotterdam 452, as in the
  extracts of 2026-12-25. With the windmills zoom 13 grows by 0.12 and 0.13 % there and zoom 14 by 0.03 and 0.09 % (transportation, building and landuse
  layers); no other feature changes.
  At zoom 14 also container terminals and depots as areas, `kind` = `terminal`: `man_made`, `industrial` or `railway` = `container_terminal`,
  or `cargo` with `container` or `depot=container` where the `landuse` is industrial, harbour, port, commercial, railway or depot; not
  buildings, water or a site under construction. They carry the `direction` of their smallest box, as the cranes. They are not a class of
  `landuse`, as the app paints a class it does not know over the ground. The planet has some 1,150 (2026-12-26).
* **`campsite` at zoom 14** (myTracks Neo's `improve-3d-old-towns-and-campsites`): the areas of campsites and caravan sites (`tourism=camp_site` or
  `caravan_site`; not buildings), `kind` = that value, with the `direction` of the whole area's smallest box, as a container terminal's. Each only
  where mapped, 1 or 0: `tents`, `caravans`, `motorhomes` (from `motorhome`; both 0 for a `backcountry` or `scout` site) and `static_caravans`
  (also `permanent_camping`). A site for motorhomes alone is a `caravan_site` with `caravans` 0. The `poi` layer's points stay as they are. In the
  region of Detmold there are 123 areas, in South Holland 178 (extracts of December 2026).
* **`power_line` at zooms 13 and 14** (myTracks Neo's `build-power-lines`): the overhead power lines (`power=line`), `kind` = `line`, with
  `voltage` (the highest, in whole kV) and `cables` (the sum of its circuits), not underground, indoors or in a tunnel. They keep their nodes, which are
  the pylons, but for the very few exactly on a straight line. A pylon (`power=tower`) is a point, `kind` = `tower`, only where it says more than
  that: `design` (`donau`, `donau_inverse`, `one-level` to `four-level`, `six-level`, `barrel`, `portal`, `h-frame`, `v-frame`, `y-frame`, `delta`,
  `bipole`, `triangle`, `asymmetric`, `flag` or `monopolar`; of several the first known), `structure` (`tubular` or `solid`), `height` in meters and
  `colour`. At zoom 14 also a `portal` (a point, a few as a line from foot to foot) and what a substation holds: its ground as an area, `kind` = `substation`,
  with `voltage`, `area` in square meters and the `direction` of its smallest box, as a tile's border cuts the ground itself; its `busbar` and `bay`
  lines; and each `transformer` but those on poles, in buildings and for measuring. Buildings and `minor_distribution` are no ground, nor is one below
  100 m² that does not say its kind. A layer of its own, as every version of the app reads `transportation`. In extracts of December 2026
  every node of a line is there in Hamburg (1,399) and South Holland (1,220), and all but five of 6,251 in the region of Detmold. With the ships
  zoom 13 grows by 0.4 to 1.2 % and zoom 14 by up to 0.5 % (transportation, building and landuse layers).
* **Ships that lie moored for good, at zoom 14** (myTracks Neo's `build-moored-ships`): `ship_type` on buildings of value `ship` or `houseboat` and on those with
  `historic` or `man_made` = `ship`: `passenger`, `cargo`, `tug` (harbour and fishing boats, too), `lightship`, `sailing`, `submarine`, `crane`,
  `barge` or `warship`, from the many spellings of `ship:type`; `ship` for a building of another value whose type is not known. A ship that is no building
  is a point of `landmark_point`, `kind` = `ship`, with `ship_type`, `length`, `width` and `direction` (an area's smallest box, as a crane's), `height` and
  `colour`; a node only with a mapped `length`, since most mark a ship that is a building, too. Wrecks are left out. No other feature changes, but ships
  of different types in one tile no longer merge into one feature.
* **`tree` at zoom 14:** each tree (`natural=tree`) as a point and each row of trees
  (`natural=tree_row`) as a line, with `leaf_type` (broadleaved, needleleaved, mixed, leafless),
  `genus`, and `height` and `crown` (the crown's diameter, `diameter_crown`) in meters.

These layers come from the transportation layer, which receives every OSM element for them
(`OsmAllProcessor`): the generated OpenMapTiles schema lists its own layers only. The lighthouses
without a building come the same way, so they need the transportation layer in the build. Measured on the
centre of Munich (20 tiles at zoom 14, Oberbayern extract): 3.82 MB gzipped before, 4.30 MB after
(+12.5 %); uncompressed the buildings grow by 31 % (their more varied attributes merge fewer of them
into one feature), the roads by 19 %, and the new layers take 400 KB (20,121 trees) and 148 KB
(6,552 points). The former `drive` set's lanes per direction, turn lanes, sidewalks, speed limits,
priority roads and other road points are not carried over: osmDrive no longer reads them.

`Building.java` also writes heights at zoom 13, for the far ground of myTracks Neo's 3D views,
where a skyline is to stand beyond the zoom-14 tiles round the place looked at:

* **Building heights at zoom 13:** a building or part that stands out carries `render_height`,
  rounded to one of the steps 25, 40, 60, 90, 130, 180, 250, 350, 500, 700 and 1000 m (the
  nearest by ratio: 25 stands for 20 to 31 m). Lower buildings carry no attribute at zoom 13, as
  before, and neither does the outline of a building relation, whose parts give its shape.
  Zoom 13 merges nearby buildings of the same attributes into blocks and drops what stays small,
  so every value splits the blocks; with the exact heights almost nothing would merge. A polygon
  with a height is kept down to a tenth of a square tile pixel (a church tower), a block without
  one from 4 square pixels on, as before. Outlines and parts are both written and are meant to be
  drawn from the ground: of 262 outlines with parts in Midtown Manhattan, 152 are more than 20 m
  lower than their parts, many of them mapped without a height. `--building_z13_heights_from`
  sets the first step written (25; 16 is the lowest, 0 writes none).
  Measured on Munich (35 tiles at zoom 13, Oberbayern extract): 1,924 KB gzipped before, 1,955 KB
  after (+1.6 %), with 3,677 polygons carrying a height beside 17,666 without; from 16 m on it is
  +4.0 %, from 40 m on +0.4 %. On the 2D map 1.2 % of the ground that buildings covered is no
  longer covered and as much is newly covered (blocks merge in other pieces, and small towers
  are kept), and 1.4 % is covered twice, where a part with a height lies on its lower outline,
  as at zoom 14.
