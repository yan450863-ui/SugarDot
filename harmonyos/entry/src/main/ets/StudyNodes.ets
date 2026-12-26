import { AccessibilityElement, AccessibilityExtensionContext } from '@kit.AccessibilityKit';
import { StudyQuestion } from './StudyQuestion';

// One traversal of the current window, never a list of other windows or a pixel buffer.
// Discard the whole result on a boundary, privacy or budget failure. Do not send truncated choices.
export class StudyNodes {
  owner: string = '';
  private windowId: number = -1;
  private count: number = 0;
  private size: number = 0;
  private lines: string[] = [];
  private live: () => boolean;
  constructor(live: () => boolean) {
    this.live = live;
  }
  private check(): void {
    if (!this.live()) throw new Error('已取消');
  }
  private async same(node: AccessibilityElement): Promise<void> {
    if (await node.attributeValue('bundleName') !== this.owner ||
        await node.attributeValue('windowId') !== this.windowId) throw new Error('窗口已变');
  }
  private async visit(node: AccessibilityElement, depth: number): Promise<void> {
    this.check();
    if (++this.count > 160 || depth > 24) throw new Error('页面过长');
    if (await node.attributeValue('isVisible') !== true) return;
    await this.same(node);
    if (await node.attributeValue('isPassword') !== false || await node.attributeValue('editable') !== false ||
        /TextInput|TextArea|RichEditor|Password|EditText|SearchField/i.test(await node.attributeValue('componentType')))
      throw new Error('含输入框');
    this.check();
    const children = await node.attributeValue('children');
    this.check();
    if (!Array.isArray(children) || children.length + this.count > 160) throw new Error('页面过长');
    if (children.length) {
      // Parent labels can duplicate or aggregate hidden/editable child values. Only use leaves.
      for (const child of children) await this.visit(child, depth + 1);
      return;
    }
    const line = (await node.attributeValue('text') || '').trim();
    if (!line) return;
    this.size += line.length + 1;
    if (this.size > 6000 || this.lines.length >= 80) throw new Error('页面过长');
    this.lines.push(line);
  }
  async read(ctx: AccessibilityExtensionContext, self: string, target: string): Promise<string> {
    this.check();
    const root = await ctx.getWindowRootElement();
    this.check();
    this.owner = await root.attributeValue('bundleName');
    if (!this.owner || this.owner === self || /^(?:com\.(?:ohos|huawei)|ohos)\.(?:systemui|launcher|settings|lockscreen|inputmethod|permissionmanager|securitycenter)(?:\.|$)/i.test(this.owner))
      throw new Error('请到题目页');
    if (target && target !== this.owner) throw new Error('非本次应用');
    this.windowId = await root.attributeValue('windowId');
    if (!Number.isInteger(this.windowId) || this.windowId < 0) throw new Error('未找到窗口');
    await this.visit(root, 0);
    this.check();
    const text = this.lines.join('\n');
    const q = StudyQuestion.fromNodes(text);
    if (!q.canSend()) throw new Error(q.error || '未找到题');
    await this.same(await ctx.getWindowRootElement());
    this.check();
    // Do not forward unrelated headers, navigation or footers over IPC. The receiving
    // process re-validates this small, canonical quiz block before involving the model.
    const kind = q.kind === '短答' ? '简答题' : q.kind + '题';
    const parts: string[] = [kind, q.stem];
    for (let i = 0; i < q.choices.length; i++) parts.push('ABCDEFGH'.charAt(i) + '. ' + q.choices[i]);
    return parts.join('\n');
  }
}
