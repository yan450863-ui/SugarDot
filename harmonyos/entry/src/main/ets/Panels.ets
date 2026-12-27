import { common } from '@kit.AbilityKit';
import { calendarManager } from '@kit.CalendarKit';
import { shareText } from './ShareInbox';

export async function openPanel(
  context: common.UIAbilityContext,
  kind: string,
  text: string,
  title: string,
  start: number,
  end: number
): Promise<string> {
  if (!text.trim() || text.length > 4000 || title.length > 120) throw new Error('input');
  if (kind === 'appLink') {
    if (text.length > 512 || !/^https:\/\/[a-zA-Z0-9.-]+\/[a-zA-Z0-9_~%.\/-]*$/.test(text))
      throw new Error('link');
    await context.openLink(text, { appLinkingOnly: true });
    return '已请求系统打开指定关联页面，未执行后续操作。';
  }
  if (kind === 'calendar') {
    if (
      text.length > 120 ||
      !Number.isSafeInteger(start) ||
      !Number.isSafeInteger(end) ||
      end <= start ||
      end - start > 604800000
    )
      throw new Error('date');
    const event: calendarManager.Event = {
      title: text,
      type: calendarManager.EventType.NORMAL,
      startTime: start,
      endTime: end,
    };
    const id = await calendarManager.getCalendarManager(context).editEvent(event);
    return id > 0 ? '用户已在日历中保存日程。' : '未保存日程。';
  }
  if (kind === 'share') return shareText(context, text);
  const params: Record<string, Object> = {};
  let type = '';
  if (kind === 'mail' && title.trim()) {
    type = 'mail';
    params['sceneType'] = 1;
    params['subject'] = encodeURI(title);
    params['body'] = encodeURI(text);
  } else if (kind === 'map' && text.length <= 120) {
    type = 'navigation';
    params['sceneType'] = 3;
    params['destinationName'] = text;
  } else if (kind === 'flight' && /^[A-Z0-9]{2}[0-9]{1,5}$/.test(text)) {
    type = 'flight';
    params['sceneType'] = 1;
    params['flightNo'] = text;
  } else if (kind === 'express' && /^[A-Za-z0-9-]{5,48}$/.test(text)) {
    type = 'express';
    params['sceneType'] = 1;
    params['expressNo'] = text;
  } else throw new Error('action');
  const callbacks: common.AbilityStartCallback = {
    onError: () => {},
    onResult: () => {},
  };
  await context.startAbilityByType(type, params, callbacks);
  return '已向系统请求应用面板，后续由用户确认；未核实实际完成。';
}
