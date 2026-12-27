import { capabilityGuides, GUIDE_TOPICS } from '../prompts/phone.js'

/** Stable tool schema, fresh scoped content on every read; no writes or network. */
export function guideDefinition(capabilities) {
  return {
    name: 'sugardot_guide',
    description: 'Read SugarDot task instructions before GitHub updates or uploads, file export, builds/conversions, screen operations, browser work, media generation or companion troubleshooting. Reuse the result until context or capabilities change. This reads documentation only; it does not enable tools or approve actions.',
    parameters: {
      type: 'object',
      properties: { topic: { type: 'string', enum: Object.keys(GUIDE_TOPICS) } },
      required: ['topic'], additionalProperties: false,
    },
    isConcurrencySafe: () => true,
    output: { schema: {}, render: (_args, value) => value.content },
    execute: async (args, exec) => {
      const { descriptors, ...options } = capabilities(exec?.agent)
      const guides = capabilityGuides(descriptors, options)
      const text = Object.hasOwn(guides, args?.topic)
        ? guides[args.topic]
        : 'This guide is unavailable in the current conversation. Use only currently offered tools; reading a guide cannot enable a capability.'
      return { content: [{ type: 'text', text }] }
    },
  }
}

/** Include deferred-but-allowed capabilities without leaking denied tools into guides. */
export function scopedCapabilities(ctx, agent, descriptors) {
  const available = name => {
    try {
      return ctx.tools.get(name, agent) !== undefined || ctx.get('androidToolScope')?.deferred?.(name, agent) === true
    } catch { return false }
  }
  return {
    descriptors: descriptors.filter(d => available(d.name)),
    deviceTools: descriptors.some(d => available(d.name)),
    shell: available('bash'),
    todo: available('todo_write'),
    guide: available('sugardot_guide'),
    webSearch: available('web_search'),
    image: available('generate_image'),
    video: available('generate_video'),
    canvas: available('canvas_read') && available('canvas_update'),
    chart: available('generate_data_chart'),
  }
}
