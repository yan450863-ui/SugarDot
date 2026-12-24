window.__ModuleLoader__.load({
  id: 'sugardot-remote-bridge',
  factory(require) {
    const { createElement, useState } = require('react')
    const { Button } = require('@deepseek-ai/dsh-client-ui-primitives')

    function ConnectPhone({ subject, rpc }) {
      const [opening, setOpening] = useState(false)
      const [error, setError] = useState('')
      if (subject.kind !== 'bundle' || subject.pkg?.name !== 'sugardot-remote-bridge' || !subject.pkg.enabled) return null
      async function open() {
        if (opening) return
        setOpening(true)
        setError('')
        try {
          const result = await rpc.call('/api', 'sugarDotPairing/open', { args: {} })
          if (!result.ok) throw new Error()
        } catch {
          setError('无法打开配对窗口，请检查局域网和插件状态。')
        } finally {
          setOpening(false)
        }
      }
      return createElement('div', null,
        createElement(Button, { variant: 'outline', size: 'sm', disabled: opening, onClick: open },
          opening ? '正在打开…' : '连接手机'),
        error && createElement('div', { role: 'alert' }, error))
    }

    function apply(ctx) {
      const slot = 'plugins.detail.actions'
      ctx.effect(() => ctx.slots.inject(slot, () => ctx.slots.register({
        name: slot,
        id: 'sugardot-connect-phone',
        order: 20,
        inject: () => ({ rpc: ctx.connection.rpc }),
      }, ConnectPhone)), 'sugardot-remote-bridge.connect')
    }
    return { inject: ['slots', 'connection'], apply }
  },
})
