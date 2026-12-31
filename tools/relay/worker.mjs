// One revocable room per device. No SSH credentials, payload storage or request logging.
export default {
  fetch(request, env) {
    const path = new URL(request.url).pathname
    const grant = request.headers.get('Authorization')
    if (request.headers.get('Upgrade')?.toLowerCase() !== 'websocket' || request.headers.has('Origin') ||
        !/^Bearer [A-Za-z0-9_-]{43}$/.test(grant) || !/^\/v1\/(listen|phone|accept\/[0-9a-f-]{36})$/.test(path))
      return new Response(null, { status: 404 })
    return env.RELAY.get(env.RELAY.idFromName(grant)).fetch(request)
  }
}

export class Relay {
  constructor(ctx) {
    this.ctx = ctx
    ctx.setWebSocketAutoResponse(new WebSocketRequestResponsePair('ping', 'pong'))
  }
  socket(tag) { return this.ctx.getWebSockets(tag).find(s => s.readyState === 1) }
  fetch(request) {
    const [, , role, ticket] = new URL(request.url).pathname.split('/')
    const listener = this.socket('listen')
    if (role === 'listen') listener?.close(1000, 'replaced')
    if (role === 'phone' && (!listener || this.ctx.getWebSockets().length >= 17))
      return new Response(null, {status:503})
    if (role === 'accept' && (!this.socket('phone:' + ticket) || this.socket('accept:' + ticket)))
      return new Response(null, {status:409})
    const [client, socket] = Object.values(new WebSocketPair())
    const id = ticket || crypto.randomUUID()
    const tag = role === 'listen' ? role : role + ':' + id
    this.ctx.acceptWebSocket(socket, [tag])
    if (role === 'phone') listener.send(id)
    return new Response(null, { status:101, webSocket:client })
  }
  peer(socket) {
    const [role, id] = this.ctx.getTags(socket)[0].split(':')
    if (id) return this.socket((role === 'phone' ? 'accept:' : 'phone:') + id)
  }
  webSocketMessage(socket, data) {
    const peer = this.peer(socket)
    if (!peer || typeof data === 'string' || data.byteLength > 65536) return socket.close(1008, 'invalid frame')
    peer.send(data)
  }
  webSocketClose(socket) { this.peer(socket)?.close(1000, 'disconnected') }
  webSocketError(socket) { this.webSocketClose(socket) }
}
