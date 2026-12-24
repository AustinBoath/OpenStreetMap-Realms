# Offline maps for OpenStreetMap Realms

Give a coding agent the entire [openstreetmap-realms](openstreetmap-realms) folder. For Claude Code copy it to .claude/skills/openstreetmap-realms in your project. For a skill uploader, compress the folder with SKILL.md immediately inside it. For chat sessions with Python file tools, attach that archive and ask the assistant to extract it and follow SKILL.md.

> Use OpenStreetMap Realms to design a walking and cycling upgrade around central Whyalla, SA. Give me an offline HTML viewer, real street context, credited offline satellite imagery if available, and an additions-only OSM file.

The builder uses Python 3.9+ standard library and bundled Leaflet 1.9.4. Save the HTML to disk and open in a browser. The initial view makes no network requests. Online OpenStreetMap requests a neighbourhood snapshot at the selected extent. Online World Imagery requests Esri tiles as you move. Selecting either sends the viewed area to that provider. Offline coverage stays within the supplied extracts. The browser previews nodes and ways, ignoring relations. Save exports the current overlay as supplied.

Review additions using the [AI Agent panel](../AGENT.md). Keep concepts on private planets.
