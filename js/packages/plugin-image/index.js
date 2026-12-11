import { randomUUID } from 'node:crypto'
import { realpath, rename, stat, unlink, writeFile } from 'node:fs/promises'
import { isAbsolute, join } from 'node:path'
import { createImageService, ImageError, IMAGE_TIMEOUT, MAX_PROMPT, normalizeConfig } from './image.js'
import { startImageGateway } from './gateway.js'

export const name = 'android-image'
export const inject = ['tools', 'workingDirectory']

async function artifactRoot(directory) {
  try {
    if (typeof directory === 'string' && isAbsolute(directory)) {
      const root = await realpath(directory)
      if (root !== '/' && (await stat(root)).isDirectory()) return root
    }
  } catch {}
  throw new ImageError('当前会话没有可访问的工作目录。', 'image_workspace_unavailable')
}

async function saveImage(root, image, signal) {
  const id = randomUUID()
  const artifact = `image-${id}.${image.extension}`
  const temporary = join(root, `.image-${id}.tmp`)
  try {
    signal?.throwIfAborted()
    await writeFile(temporary, image.bytes, { mode: 0o600, flag: 'wx', signal })
    signal?.throwIfAborted()
    await rename(temporary, join(root, artifact))
    return artifact
  } catch {
    await unlink(temporary).catch(() => {})
    if (signal?.aborted) throw new ImageError('生图请求已取消。', 'image_cancelled', 499)
    throw new ImageError('图片已生成，但无法写入会话工作目录。', 'image_write_failed', 500)
  }
}

export function imageTool(ctx, current, generate) {
  return {
    name: 'generate_image',
    description: 'Generate an image from text when the user asks for an image. Omit model to use the configured default or give an exact configured provider/model ID. Returns a saved workspace file. Link the returned file in the final answer. Do not resubmit failed or timed-out generation without user instruction, since an upstream may already have charged for it.',
    parameters: {
      type: 'object', required: ['prompt'], additionalProperties: false,
      properties: {
        prompt: { type: 'string', maxLength: MAX_PROMPT, description: 'What the user wants the picture to show.' },
        model: { type: 'string', description: 'Optional provider/model route explicitly selected by the user.' },
        size: { type: 'string', description: 'Optional size supported by the selected upstream.' },
        quality: { type: 'string' },
        background: { type: 'string' },
        output_format: { type: 'string' },
      },
    },
    timeoutMs: IMAGE_TIMEOUT + 10_000,
    isConcurrencySafe: () => false,
    output: { schema: {}, render: (_args, value) => [{ type: 'text', text: `已生成图片：[${value.path}](./${value.path})` }] },
    async execute(args, exec) {
      const session = exec.agent?.session
      const directory = session === undefined ? undefined : ctx.workingDirectory.get(session)
      const root = await artifactRoot(directory)
      const image = await generate(current(), args, exec.signal)
      return { path: await saveImage(root, image, exec.signal) }
    },
  }
}

export function apply(ctx, { startGateway = startImageGateway } = {}) {
  let config = normalizeConfig()
  let gateway
  let disposal = false
  let pending = Promise.resolve()
  let unregisterTool
  let gatewayError
  const status = () => ({ gatewayListening: Boolean(gateway), ...(gatewayError ? { gatewayError } : {}) })
  const generate = createImageService()
  const current = () => config
  const configure = (params, lifetime) => {
    const next = normalizeConfig(params)
    const update = async () => {
      if (disposal) return status()
      lifetime?.throwIfAborted()
      const previousKey = config.gatewayKey
      config = next
      gatewayError = undefined
      if (next.routes.size && !unregisterTool) unregisterTool = ctx.tools.register(imageTool(ctx, current, generate))
      else if (!next.routes.size && unregisterTool) {
        unregisterTool()
        unregisterTool = undefined
      }
      if (gateway && (!next.gatewayEnabled || !next.gatewayKey || previousKey !== next.gatewayKey)) {
        await gateway.close()
        gateway = undefined
      }
      if (!disposal && !gateway && next.gatewayEnabled) {
        if (!next.gatewayKey) gatewayError = 'missing_gateway_key'
        else {
          try { gateway = await startGateway(current, generate) }
          catch (error) { gatewayError = error?.code === 'EADDRINUSE' ? 'gateway_port_in_use' : 'gateway_start_failed' }
        }
      }
      return status()
    }
    const result = pending.then(update)
    pending = result.catch(() => {})
    return result
  }
  ctx.on('sdk-extensions/resolve', method => {
    if (method === 'android/image/configure') return configure
    if (method === 'android/image/status') return status
    return undefined
  })
  ctx.effect(() => () => {
    disposal = true
    if (unregisterTool) unregisterTool()
    pending.then(() => gateway?.close()).catch(() => {})
  }, 'android-image: gateway')
}
