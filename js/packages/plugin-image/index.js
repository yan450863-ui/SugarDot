import { pipeline } from 'node:stream/promises'
import { createWriteStream } from 'node:fs'
import { setTimeout as delay } from 'node:timers/promises'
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
  let unregisterVideo
  const configureVideo = ({ enabled }) => {
    if (!disposal && enabled === true && !unregisterVideo) unregisterVideo = ctx.tools.register(videoTool(ctx))
    if (enabled !== true && unregisterVideo) { unregisterVideo(); unregisterVideo = undefined }
    return { enabled: Boolean(unregisterVideo) }
  }
  configureVideo({ enabled: process.env.DSH_VIDEO_ENABLED === '1' })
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
      if (typeof params?.videoEnabled === 'boolean') configureVideo({ enabled: params.videoEnabled })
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
    if (method === 'android/video/configure') return configureVideo
    if (method === 'android/image/configure') return configure
    if (method === 'android/image/status') return status
    return undefined
  })
  ctx.effect(() => () => {
    disposal = true
    unregisterVideo?.()
    if (unregisterTool) unregisterTool()
    pending.then(() => gateway?.close()).catch(() => {})
  }, 'android-image: gateway')
}

export function videoTool(ctx) {
  return {
    name: 'generate_video',
    description: 'Generate a video only on explicit user request. Link the saved MP4. Never resubmit a failed or timed-out job without user approval.',
    parameters: { type: 'object', required: ['prompt'], additionalProperties: false,
      properties: { prompt: { type: 'string', minLength: 1, maxLength: MAX_PROMPT } } },
    timeoutMs: 610000,
    isConcurrencySafe: () => false,
    output: { schema: {}, render: (_, value) => [{ type: 'text', text: `已生成视频：[${value.path}](./${value.path})` }] },
    async execute({ prompt }, exec) {
      const root = await artifactRoot(ctx.workingDirectory.get(exec.agent?.session))
      const transport = globalThis[Symbol.for('dsh.android.privacyFetch')]
      if (!transport || !prompt?.trim()) throw new Error('视频生成服务不可用或提示词为空')
      const signal = AbortSignal.any([AbortSignal.timeout(600000), ...(exec.signal ? [exec.signal] : [])])
      const request = async (path, body) => {
        signal.throwIfAborted()
        const reply = await transport('http://dsh-magpie.internal/v1/videos' + path, {
          method: body ? 'POST' : 'GET', headers: { 'content-type': 'application/json' }, body, signal, redirect: 'error',
        }, { kind: 'video', restoreResponse: false })
        if (!reply.ok) {
          await reply.body?.cancel()
          throw new Error(`视频请求失败 (${reply.status})，请勿重复提交`)
        }
        return reply
      }
      const { id } = await (await request('', JSON.stringify({ prompt }))).json()
      if (!/^video_[\w.-]+$/.test(id)) throw new Error('视频任务编号无效')
      for (;;) {
        const job = await (await request('/' + id)).json()
        if (job.status === 'completed') break
        if (job.status === 'failed' || job.status === 'cancelled') throw new Error('视频生成未完成')
        await delay(4000, undefined, { signal })
      }
      const video = await request('/' + id + '/content')
      const name = `video-${randomUUID()}.mp4`
      const temp = join(root, '.' + name + '.tmp')
      let bytes = 0
      try {
        await pipeline(video.body, async function* (chunks) {
          for await (const chunk of chunks) {
            bytes += chunk.length
            if (bytes > 256 * 1024 * 1024) throw new Error('视频超过 256 MB')
            yield chunk
          }
        }, createWriteStream(temp, { flags: 'wx', mode: 0o600 }), { signal })
        if (!bytes) throw new Error('视频内容为空')
        await rename(temp, join(root, name))
        return { path: name }
      } finally { await unlink(temp).catch(() => {}) }
    },
  }
}
