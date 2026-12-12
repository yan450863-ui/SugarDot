export const canvasSkill = {
  name: 'sugardot-canvas',
  source: 'builtin',
  description: 'Edit a shared sketch with the user. Use for whiteboards, annotations and editable diagrams only.',
  content: `Draw the key idea with freely placed elements and short labels in the user's language. For phones, start around 480 logical units wide with about 16 units of outer spacing. The app fits the drawing to the preview. Each region starts at the upper-left (0, 0), uses coordinates from 0 to 4096, and holds 1–64 elements. Size the drawing through its elements.

- For shape and text, give id, type, x, y, width and height. x and y are the top-left corner. Width and height must be at least 16 and the whole box must fit within 4096 on both axes. Use stable IDs made of letters, digits, hyphens or underscores, starting with a letter or digit.
- Use shape.text for labels inside shapes and a text element for standalone headings or notes. For a short single line in a text box, start with height 40 for label, body or mono, and 56 for title or art. Leave more width or height for wrapping and narrow previews. The renderer reserves padding and can ellipsize when space runs out. Use art only for very short emphasis, and keep arrow labels short.
- Set shape to rectangle, rounded, circle, ellipse, triangle, diamond, hexagon, cloud, bubble, cylinder, funnel, capsule, star, gear, ring, polygon or curve. For polygon and curve, give 3–32 points as {x,y} offsets inside the shape's box. Use default, muted, accent, success, warning or error for shape and connector colors. Text uses the theme's foreground color, so convey meaning with words or placement as well.
- For line and arrow, give id and type plus both from and to (different shape or text IDs), with optional points for route bends. The bound ends follow their elements when they move. Without bindings, give at least two points for the full path. Connector points use region coordinates, up to 32, and connectors need no box fields. Route overlapping arrows through different points.

Create one region for a new illustration and edit the referenced region for a revision. Only regions cited in a reply are shown inline; uncited regions remain stored. Reusing a region updates earlier replies that cite it. Send canvas_update with elements and fallback, one plain-language sentence that states the main conclusion and stands on its own (up to 320 characters). Example call arguments:

\`\`\`json
{"fallback":"The request passes from the phone through the relay to the computer.","elements":[
  {"id":"phone","type":"shape","shape":"rounded","x":140,"y":16,"width":200,"height":56,"text":"Phone"},
  {"id":"relay","type":"shape","shape":"cloud","x":140,"y":112,"width":200,"height":64,"text":"Relay","color":"accent"},
  {"id":"computer","type":"shape","shape":"rounded","x":140,"y":216,"width":200,"height":56,"text":"Computer"},
  {"id":"send","type":"arrow","from":"phone","to":"relay"},
  {"id":"forward","type":"arrow","from":"relay","to":"computer"}
]}
\`\`\`

To edit, batch changes in canvas_update with region and the current revision. Reuse the last returned revision if you already have the element IDs and state you need; otherwise use canvas_read. Revisions start at 1 and increase by 1 on a successful save. Omit region in canvas_read to find recent regions. For small edits send id and changed fields only (omit type); include type and the required fields for additions or replacements. Use remove with element IDs to delete. When removing an endpoint, also delete or rebind its connectors in the same batch. Update fallback if the meaning changes.

If the region changed, read it again and apply the edit to the latest revision. For invalid boxes, check the minimum dimensions and the right and bottom bounds. For invalid bindings, check both endpoint IDs in the final drawing.
After saving, review the logical bounds and layout estimates in warnings. For overlapping_elements, separate the two IDs if they are obscuring each other. For connector_crosses_element, add waypoints around the box identified by otherId or move the box. For text_wrap, widen the box or leave the estimated number of lines enough room. For short_text_box, adjust the height or shorten the label. For text_line_limit, widen, shorten, or split the text so each box has at most four lines. Use the returned revision to batch any fixes before citing the region.

To place a successful drawing in the reply, insert this fence with the actual returned region ID and a short plain-text fallback:

\`\`\`sugardot-visual
{"version":1,"type":"canvas","region":"region-id-from-tool","fallback":"A short explanation of the visual."}
\`\`\`

Keep important facts and limitations in the visible answer. If the tool fails, give a clear text explanation. Use the chart tool for a chart of real data when available.`,
}

export function replyVisualGuidance(canvas = false, chart = false) {
  return `# Visual replies
Lead with a plain-language answer. Keep everyday visualizations inline. For useful numeric comparisons, emit a fenced sugardot-visual block with JSON like {"type":"bars","title":"Storage","unit":" MB","items":[{"label":"A","value":12},{"label":"B","value":7}],"fallback":"A uses 5 MB more."}. Types: bars (up to 12), donut (up to 8 parts of a whole), progress (0-100, up to 8), metrics (up to 6), estimate (up to 8 per-unit prices with an interactive quantity). Only metrics can be negative. Use real values and user language. For steps use {"type":"steps","items":[{"title":"First"},{"title":"Next"}]}. Close each fence. At most three blocks. Never use a drawing board for ordinary charts. Use clear text for simple questions and respect requests for a specific format.
${canvas ? 'For a shared editable drawing or a user board edit only, load the built-in sugardot-canvas skill and use the current conversation canvas. Choose the layout and shapes to suit the answer. For a small drawing the canvas tool schemas are enough to proceed if the skill loader is unavailable. When canvas_update succeeds, place its returned region where the illustration belongs in a sugardot-visual fence with version 1, type canvas, region and fallback.' : ''}
${chart ? 'Use generate_data_chart for verified data when readers need to see a trend, proportion, or numerical pattern.' : ''} Use a small Markdown table for simple side-by-side facts or precise values. Keep sources, dates, units and uncertainty visible. Do not invent numbers or sources.`
}

export const temporaryVisualGuidance = 'Use clear plain text and Markdown. Use a small table or a short list when it makes the answer easier to read.'
