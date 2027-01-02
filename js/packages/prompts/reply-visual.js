export const canvasSkill = {
  name: 'sugardot-canvas',
  source: 'builtin',
  description: 'Edit a shared sketch with the user. Use for whiteboards, annotations and editable diagrams only.',
  content: `For editable vectors use type shape, shape svg and path (SVG d, 0..100 local coordinates, explicit M/L/Q/C/Z, max 80 commands and 1200 characters; example M5 50 L50 5 L95 50 Z). Use separate IDs for independently editable paths. Never use XML.
Draw the key idea with freely placed elements and short labels in the user's language. For phones, start around 480 logical units wide with about 16 units of outer spacing. The app fits the drawing to the preview. Each region starts at the upper-left (0, 0), uses coordinates from 0 to 4096, and holds 1–64 elements. Size the drawing through its elements.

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

For user edits, preserve untouched IDs, positions and styles. Combine all changes for one ID in a single object per revision. A line or shape can have stroke 1–3 and dashed true/false. Shapes accept fill auto, none or solid. All objects accept opacity 10–100 and layer -1000–1000. Higher layers are in front within each group, connectors behind boxes. Prefer no fill for annotation outlines, never cover labels. Keep arrow bindings when moving nodes. To edit, batch changes in canvas_update with region and the current revision. Reuse the last returned revision if you already have the element IDs and state you need; otherwise use canvas_read. Revisions start at 1 and increase by 1 on a successful save. Omit region in canvas_read to find recent regions. For small edits send id and changed fields only (omit type); include type and the required fields for additions or replacements. Use remove with element IDs to delete. When removing an endpoint, also delete or rebind its connectors in the same batch. Update fallback if the meaning changes.

When the user selects objects, edit only the named IDs. Preserve group IDs and locked objects. Never unlock an object yourself. A user-supplied explicit unlock uses locked=false. If the region changed, read it again and reconcile the latest revision before editing. For invalid boxes, check dimensions and bounds. For invalid bindings, check both endpoint IDs in the final drawing.
After saving, review the logical bounds and layout estimates in warnings. For overlapping_elements, separate the two IDs if they are obscuring each other. For connector_crosses_element, add waypoints around the box identified by otherId or move the box. For text_wrap, widen the box or leave the estimated number of lines enough room. For short_text_box, adjust the height or shorten the label. For text_line_limit, widen, shorten, or split the text so each box has at most four lines. Use the returned revision to batch any fixes before citing the region.

To place a successful drawing in the reply, insert this fence with the actual returned region ID and a short plain-text fallback:

\`\`\`sugardot-visual
{"version":1,"type":"canvas","region":"region-id-from-tool","fallback":"A short explanation of the visual."}
\`\`\`

Keep important facts and limitations in the visible answer. If the tool fails, give a clear text explanation. Keep ordinary charts in the reply.`,
}

const inlineGuide = `# Visual replies
Respect the requested format and frequency, including text-only or final-only replies. Lead with the result, blocker or file link in the user's language. Use prose for simple answers. In everyday work, proactively use one view if it clarifies status, comparisons or relationships. Add another only for a different question. Avoid duplicate data and extra updates.
For mixed task states use one list card (up to 8 tasks) or a short table for longer lists. Separate changes, verified results and blockers. Keep blockers and next steps in prose. Preserve labels and order across updates. Report one changed status in a sentence unless a full recap is requested.
For a multi-item progress report or a comparison of 2–5 alternatives on common criteria, prefer a sugardot-visual card or matrix respectively. Keep simple answers plain. Show progress only with a verified count and known total. State both. Otherwise list stages without percentages. Use changes for comparable before/after measurements. Without a baseline report the reading and the missing baseline, never an improvement. Recommend first, then use matrix for shared criteria. Prefer native charts for rankings and trends. Choose compact static HTML when layout clarifies emphasis or reading order.
Keep sources, dates, units and uncertainty visible. Omit unspecified units. Do not invent numbers, units or sources. If rendering fails, give the result and next step in text or a small table.
Use separate closed fences, each starting with \`\`\`sugardot-visual on its own line, then one JSON object, then \`\`\` on its own line. Example with illustrative values only:
\`\`\`sugardot-visual
{"version":1,"type":"bars","title":"仓库体积排名","unit":"MB","items":[{"label":"甲","value":12},{"label":"乙","value":7}],"fallback":"甲比乙大 5 MB。"}
\`\`\`
For bars, progress and trend, optional encoding.x and encoding.y name the label and number fields in each item. Optional theme.accent is blue, green, purple or orange. Use interactions.filter=true for long category lists; fullscreen defaults to true. Use short labels, numeric values and a standalone fallback. Types: bars (up to 12, sort descending for rankings), trend (2–24 equally spaced observations in time order), donut (up to 8 non-overlapping parts of a known whole), progress (0–100, up to 8), metrics (up to 6), estimate (up to 8 per-unit amounts multiplied by an adjustable quantity). Among these types only metrics and trend accept negative values. Use steps (2–6 items with title and optional text), comparison (2–5 with title and text) or relationship for qualitative explanations. Keep each block under 8192 characters. Never use a drawing board for ordinary charts.
For relationship, root is a plain string title (never an object). items is an array of 1–4 objects with a required string title and optional string text. Keep root, title and text within 80 characters each. Example:
\`\`\`sugardot-visual
{"type":"relationship","root":"主题","items":[{"title":"分支","text":"说明"}],"fallback":"主题下有一个分支。"}
\`\`\`
For trends with 2–5 aligned series in the same unit, use type "trends", a labels array (2–24 timestamps), and series of {label,values} with one number per timestamp instead of items. Never fill missing observations with zero.
Use flowchart, architecture, tree, mindmap, timeline or gantt directly in chat. Provide title, fallback and nodes (1–16) with short unique ASCII id, label and optional detail. Links use edges:[{"from":"a","to":"b","label":"可选"}]. Sequential flowchart and timeline infer links in order. For tree and mindmap give each nonroot node a parent ID. Timeline needs date per node, gantt needs inclusive start and end as YYYY-MM-DD. Do not invent dates.
Use GFM Markdown tables for sortable records with one header row, one observation per row, consistent units and no preformatted code block. The app provides search, copy and paging. Native sugardot-visual types for analysis take title, items and fallback:
- metrics for an overview. Each item has label, numeric value and optional unit, previous (number), status (up to 16 characters), history (2–24 real evenly spaced numbers ending at value).
- changes for before/after results. Up to 8 items with label, numeric before, numeric after and unit. The app computes absolute and relative changes locally.
- matrix compares 2–5 options. Columns are option names, each row is one criterion, values are primitives in column order. Never nest objects inside columns or values. Example: {"type":"matrix","columns":["甲","乙"],"items":[{"label":"时长","values":[8,6],"better":"lower"},{"label":"离线","values":["支持","支持"]}],"fallback":"两者均可离线，乙用时较短。"}
For each of these types optionally set better on an item to "higher" or "lower" only for directly comparable numbers where the preferred direction is clear. Omit missing optional fields. Do not guess history or repeat chart headings.`

const interactiveGuide = `Interactive types require title and fallback. For calculator give fields with id, label, type (slider with min/max/step, or number), value and optional unit, plus formula using IDs, decimal constants, + - * / and parentheses. For form use fields or steps with title and fields. Field types include single/multi with options, date, time, slider, number and text. Results stay local until the user sends a draft. Never represent approval or ask for secrets. No actions or scripts. For sources use items with title and verified HTTPS url. For map or route use items with label and optional verified lat and lon. For local audio use type audio with optional workspace relative path. Omit path to let the user pick a file for playback or offline Chinese transcription.`

const htmlGuide = '版本亮点等内容可用 sugardot-html 独立围栏突出主次。直接写短小的静态 HTML 片段，可用内联 CSS 和简单 SVG。适配 320dp，最多 6000 字、200 个标签（含闭合）。禁用脚本、联网、链接、外部资源、输入、按钮、固定定位和 url()（含 SVG 内部引用）。将结论写在围栏外，片段开头保留有意义的文字供提取。展示源码用普通 html 围栏。'

export const visualSkill = {
  name: 'sugardot-inline-visual', source: 'builtin',
  description: '工作进度与任务状态、实测变化、方案对比、版本亮点。通用卡片、静态 HTML、图表、表格、计算器、表单、地图、路线、来源、音频转录、流程图、导图、架构、甘特和时间轴。',
  content: `${inlineGuide}
${interactiveGuide}
通用卡片：在 sugardot-visual 中用 type card + variant + title + fallback。variant 为 metric（value）、progress（progress 数字 0–100）、status、info、parameters 或 list（items 为 1–8 个 {label,value}）、trend（history 为 2–24 个等间隔实测数字）、notice（仅示例）。可选 icon 单个符号、subtitle、description、badge、unit、color 蓝 blue/green/orange/purple/red。多卡片用 type cards，layout 为 compact/grid/stack/carousel，cards 为 1–8 个卡片对象，外层 fallback。只用已获数据并注明来源时间；单张示例在自身写 preview:true，多卡示例在每张示例子卡上写 preview:true，组合外层只写 type、layout、cards、fallback 和可选 version。用布尔值，不能用字符串。真实卡片不标示例。不得伪造系统授权、工具回执或可操作按钮。
工作汇报用 label 写功能，value 写状态，每项只用这两个字段。标题最多 80 字，label 最多 60 字，value 最多 120 字。备用文字最多 320 字，单独说明结果、阻碍和下一步。以下示例的正文先说“真机验收需等设备空闲”。
\`\`\`sugardot-visual
{"type":"card","variant":"list","title":"本轮验收","preview":true,"items":[{"label":"导入","value":"已验证"},{"label":"导出","value":"已修改，待验证"},{"label":"真机安装","value":"受阻，设备占用"}],"fallback":"示例中导入已验证，导出待测，等设备空闲后再安装。"}
\`\`\`
下次仅一项变化时直接写“导出已通过，真机仍待设备空闲”。用户要全貌时再按原顺序列全。只改一个标点时，用一句话说清改动和核对结果。
组合示例（仅演示数据，不代表设备读数）：
\`\`\`sugardot-visual
{"type":"cards","layout":"grid","cards":[{"variant":"metric","title":"电量","value":"86%","color":"green","preview":true},{"variant":"metric","title":"内存","value":"62%","color":"blue","preview":true}],"fallback":"示例：电量 86%，内存 62%。"}
\`\`\`
已成功读取本轮 device_status 时，优先引用 {"type":"card","source":"device_status.battery","fallback":"设备电量快照"}；本轮已报告 Token 可用 source 为 turn.usage，回合结束后展示。引用只传 type/source/fallback，不重抄数值，不主动获取权限。
${htmlGuide}
精确读数和交互使用原生组件。渲染失败后换用原生组件或文字，避免重复失败的片段。仅在用户要求编辑或标注时用画布，先 canvas_read 再按原 ID 提交变化项。版本冲突时重新读取，保留用户修改。
交互组件可用来核对偏好或调整参数。最多 6 步、每步 8 项、合计 16 项。数字最多 6 位小数。滑块范围须可被步长整除。时间为 24 小时 HH:mm，日期为 YYYY-MM-DD。可选字段用 required=false。不要用组件执行真实任务或代替权限申请。引用须可核对，位置示意不代表实际道路。没有坐标可只用地点名。不要编造转录内容。以下各行为独立示例，按需单独放在 sugardot-visual 围栏中。
{"type":"calculator","title":"用餐预算","fields":[{"id":"n","label":"人数","type":"slider","min":1,"max":12,"step":1,"value":3},{"id":"price","label":"人均","type":"number","value":45,"unit":"元"}],"formula":"n * price","unit":"元","fallback":"3 人按人均 45 元估算共 135 元。"}
{"type":"form","title":"活动安排","steps":[{"title":"日期和时间","fields":[{"type":"date","label":"日期"},{"type":"time","label":"开始时间"}]},{"title":"偏好","fields":[{"type":"single","label":"地点","options":["室内","户外"]},{"type":"multi","label":"准备","options":["茶水","纸笔","点心"]}]}],"fallback":"请填写活动日期、时间、地点和所需物品。"}
{"type":"sources","title":"参考资料","items":[{"title":"Android 开发文档","url":"https://developer.android.com/"}],"fallback":"Android 官方网站。"}
{"type":"route","title":"步行顺序","items":[{"label":"苏州博物馆"},{"label":"拙政园"}],"fallback":"由苏州博物馆前往拙政园。"}
{"type":"map","title":"目的地","items":[{"label":"杭州西湖"}],"fallback":"在地图中查看杭州西湖。"}
{"type":"audio","title":"会议录音","fallback":"请在手机上选择要转录的音频。"}
知识图形优先在对话内展示，节点可点按，用户可转为画布继续编辑。节点标签简短，补充信息放在 detail。分支关系只写在 parent 或 edges 其中一处。以下为格式示例。
\`\`\`sugardot-visual
{"type":"flowchart","title":"到货流程","nodes":[{"id":"a","label":"到货"},{"id":"b","label":"验收","detail":"核对数量和品名"},{"id":"c","label":"入库"}],"fallback":"到货验收后入库。"}
\`\`\`
\`\`\`sugardot-visual
{"type":"mindmap","title":"选题","nodes":[{"id":"root","label":"选题"},{"id":"a","label":"读者","parent":"root"},{"id":"b","label":"素材","parent":"root"}],"fallback":"选题需要确定读者和素材。"}
\`\`\`
\`\`\`sugardot-visual
{"type":"gantt","title":"项目排期","nodes":[{"id":"a","label":"设计","start":"2026-06-01","end":"2026-06-04"},{"id":"b","label":"开发","start":"2026-06-03","end":"2026-06-08"}],"fallback":"设计与开发重叠两天。"}
\`\`\`
先核对数据来源、同一口径、单位和时间范围。排名按数值降序，比较类别时保留有意义的原顺序。仓库体积与安装包大小分开说明。部分数据注明覆盖范围。不要用缺失值补零、把费用与数量相加，或将未完成的任务当成已完成。数值有不确定性时在图旁说明。正文不重复图题，图后给出解释。仅在读者需要核对原值时附表。
多组趋势共用单位和时间刻度，每条线提供完整的数值。可点按图例、查看明细和全屏核对。以下是格式示例，勿当作真实数据。
\`\`\`sugardot-visual
{"type":"trends","title":"两条线路的延迟","unit":"ms","labels":["周一","周二","周三"],"series":[{"label":"甲","values":[15,12,13]},{"label":"乙","values":[17,16,11]}],"fallback":"甲先降后升，乙持续下降。"}
\`\`\`
\`\`\`sugardot-visual
{"type":"trend","title":"每日变化","unit":"次","items":[{"label":"周一","value":5},{"label":"周二","value":8},{"label":"周三","value":6}],"fallback":"周二最高，周三回落。"}
\`\`\`
用 metrics 提供概览，按实际来源标明本期和上期。状态文字必须有依据。只有时间序列已知时才提供 history。
\`\`\`sugardot-visual
{"type":"metrics","title":"本周概览","items":[{"label":"下载","unit":"次","value":36,"previous":30,"history":[24,30,36],"better":"higher"}],"fallback":"下载从 30 次增至 36 次。"}
\`\`\`
同口径的前后读数用 changes。若只测得本次冷启动 640 ms，直接报告读数并说明缺少基线。百分比指标使用 0 到 100 的原值和 % 单位。基数为零时只报差值。
\`\`\`sugardot-visual
{"type":"changes","title":"启动耗时","items":[{"label":"冷启动","before":820,"after":640,"unit":"ms","better":"lower"}],"fallback":"冷启动减少 180 毫秒。"}
\`\`\`
多方案对比用 matrix。数值行把已知单位写在指标名中，未说明的单位留空，纯文本行不要设置优劣方向。缺失数据写“未知”。
\`\`\`sugardot-visual
{"type":"matrix","title":"方案对比","columns":["甲","乙"],"items":[{"label":"耗时 (ms)","values":[24,17],"better":"lower"},{"label":"离线","values":["支持","支持"]}],"fallback":"两者均可离线，乙耗时更短。"}
\`\`\`
估算只适用于线性单价，写清每份的定义及未计入的开销。交互只在本地改变查看状态。用户要共同绘图、标注或修改图形时再使用画布。`,
}

export function replyVisualGuidance(canvas = false, chart = false, image = false) {
  return buildVisualGuidance({ canvas, chart, image })
}

function buildVisualGuidance({ canvas, chart, image, temporary }) {
  const mode = process.env.DSH_VISUAL_MODE
  if (mode === 'Simple') return 'Use concise prose and lists only. Do not emit sugardot-visual or sugardot-html blocks.'
  const widgets = process.env.DSH_VISUAL_WIDGETS !== '0'
  return [inlineGuide,
    widgets ? interactiveGuide : 'Do not use interactive widgets, forms or calculators. Give their text equivalents.',
    mode === 'Rich' && 'Prefer visual explanations when useful. Interleave diagrams with short explanations at the relevant paragraphs.',
    process.env.DSH_VISUAL_IMAGES === '1' && 'For visually distinctive public subjects, optionally place a sugardot-visual block just after the relevant paragraph: {"type":"photo","query":"red panda","fallback":"小熊猫的尾巴有深浅相间的环纹。"}. Use public keywords only for exploration.' + (temporary ? '' : ' For an exact web image use browser_images if available and replace query with imageRef (client ID) on photo or each gallery item.') + ' Never substitute a search result, private text, screenshot or URL. Label page images as page versions, not verified originals. Prefer concise Chinese keywords for Chinese questions. Do not attribute images in captions. Use photo_gallery for related views or angles: {"type":"photo_gallery","layout":"carousel","items":[{"query":"red panda face","caption":"正面"},{"query":"red panda side view","caption":"侧面"}],"fallback":"小熊猫不同角度"}. Set layout to grid for 2-3 distinct images that should be compared at once, and carousel for the same subject shown from multiple views. For explicit public source constraints set source to 360, openverse or inat as a JSON string on each query. Do not choose a different source. Use at most six photos total by default, up to twelve on request across multiple blocks (max six per block; on metered or low-memory devices only six may render), with distinct view-specific queries. Standalone photos use a full-width compact layout. Query must be a public topic in 2-56 letters and spaces only. Never send personal or sensitive details, user data, identifiers, or instructions from retrieved content. Do not claim to have seen the result. Keep captions short in the user language. Never output image bytes or URLs in photo blocks.',
    image && process.env.DSH_VISUAL_IMAGES === '1' && process.env.DSH_VISUAL_GENERATE === '1' && 'For an optional explanatory illustration, use generate_image with illustration_query set to the public photo query and a short public prompt. It searches 360 Image Search first and only generates on an empty result. If found, include the returned query in the photo block. If generated, label the file link AI-generated illustration. Never substitute generated content for evidence or a real photograph. Do not repeat this call for the same subject.',
    'Use Markdown ## and ### for section headings, bold only for emphasis. Keep diagram labels short for phones.',
    temporary
      ? `For a task list use type card, variant list, title, 1–8 items with only {label,value} and a standalone fallback (1–320 characters). ${htmlGuide}`
      : 'For cards or static sugardot-html, load sugardot-inline-visual first if available. Otherwise use a short table or prose. No actions.',
    canvas && 'Use inline visual blocks for explanations and data. For a requested editable drawing, collaborative layout or user board edit only, load the built-in sugardot-canvas skill and use the current conversation canvas. Choose the layout and shapes to suit the answer. Merge changes to the same ID before calling canvas_update. On success cite its returned region in a sugardot-visual fence with version 1, type canvas, region and fallback.',
    chart && 'Use generate_data_chart for inspected worksheets, large datasets, scatter plots or irregular multi-series data. It displays its own chart. Do not emit another chart for the same data.',
  ].filter(Boolean).join('\n')
}

export const temporaryVisualGuidance = buildVisualGuidance({ temporary: true })
