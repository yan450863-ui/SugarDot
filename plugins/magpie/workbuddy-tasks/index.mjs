import { createClient } from './client.mjs';

export default async function workBuddyTasks() {
  const client = createClient({ accessToken: () => process.env.SUGARDOT_WORKBUDDY_ACCESS_TOKEN });
  const tool = {
    task_status: {
      description: '查询指定的 WorkBuddy 云端任务状态，只接受该用户显式提供或本次提交返回的任务 ID。',
      args: { type: 'object', additionalProperties: false, required: ['taskId'], properties: {
        taskId: { type: 'string', pattern: '^[A-Za-z0-9_-]{1,128}$' },
      } },
      execute: ({ taskId }, ctx) => client.status(taskId, ctx?.abort),
    },
  };
  // Only for an owner-controlled, dedicated host whose MCP client asks before calling this tool.
  if (process.env.SUGARDOT_WORKBUDDY_ENABLE_CREATE === '1') tool.create_task = {
    description: '在 WorkBuddy 中实际创建云端任务。只在用户明确要求发送且客户端已取得本次发送确认后调用。只发送用户确认的内容。提交状态未知时不要自动重试。',
    args: { type: 'object', additionalProperties: false, required: ['prompt'], properties: {
      prompt: { type: 'string', maxLength: 8000 },
      name: { type: 'string', maxLength: 100 },
    } },
    execute: (input, ctx) => client.create(input, ctx?.abort),
  };
  return { tool };
}
