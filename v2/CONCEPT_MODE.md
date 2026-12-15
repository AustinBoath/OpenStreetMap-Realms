# PlanetStack Concept Mode

Status: design specification, not implemented.

Earth Concept Mode uses a real-world basemap with an isolated editable local OSM database. Fork upstream iD at a pinned revision, retaining its licence. Add an Import from OpenStreetMap toolbar action with bounding-box selection, size estimate, confirmation, progress and cancellation.

## Import contract
POST /realms/concept/imports with bbox [west,south,east,north] creates a background job. Validate coordinates, authorization, area and quotas. Use a fixed allowlisted upstream source, never a user-provided URL. Small extracts may use the OSM map API within its limits; larger regions use regional PBF extracts and dependency-aware clipping. Preserve complete ways and necessary relation members; report incomplete relations. Respect upstream rate limits and attribution. Cache extracts and record source timestamp and licence. Do not bulk download public OSM tiles.

Maintain mapping from upstream element type/id/version to local element IDs. Import transactionally, remap references, preserve tags, and make repeat imports idempotent. Never silently overwrite local edits. Keep a baseline snapshot for comparison and reset. Record import provenance separately from local edit history.

## Editing and rendering
Configure iD API, OAuth, upload and imagery endpoints to the local realm. Disable public OSM upload paths and external OAuth fallback. Local changesets use the Rails Port API. Render local edits via osm2pgsql/PostGIS/Mapnik and official Carto. Provide original/concept comparison and optional proposed infrastructure overlay; use proper tunnel/layer tags. Avoid duplicate baseline features under modified areas by masking or rendering a merged local dataset.

## Publication
Export OSM XML/PBF and share read-only concept maps. Future Cloud publishing is explicit opt-in. Label all concepts unofficial and hypothetical. Retain OpenStreetMap contributor attribution and comply with ODbL derivative database obligations. Never upload speculative infrastructure to public OSM.

## Acceptance test
Import Adelaide CBD, verify roads/buildings and reference integrity, draw a proposed motorway tunnel, save a local changeset, verify updated rendering, compare baseline, reimport without losing edits, export and verify no public OSM write requests. Test offline editing after import, cancellation, oversized requests, and failed import rollback.

Implementation depends on the unfinished Rails/Carto runtime and iD integration. No release should advertise this feature until acceptance tests pass.
