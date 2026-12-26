// A screen is untrusted input, not a prompt. Keep layout until the question has been isolated.
// Never infer a letter from a partial stem or fuzzy numeric/operator similarity.
const LETTERS: string = 'ABCDEFGH';

function tidy(value: string): string {
  return value
    .trim()
    .replace(/[ \t\u3000]+/g, ' ')
    .replace(/？/g, '?')
    .replace(/，/g, ',');
}
function joinLine(left: string, right: string): string {
  const space = /[a-zA-Z0-9]$/.test(left) && /^[a-zA-Z0-9]/.test(right);
  return left + (space ? ' ' : '') + right;
}
function noise(line: string): boolean {
  return (
    /^(?:[<‹←]\s*)?(?:学习通|超星学习通|驾考宝典|智慧树|知到|雨课堂|微信小程序|小程序|答题卡|返回|关闭|收藏|纠错|分享|退出|更多|专项练习|顺序练习|模拟考试|答题中|课堂练习|本题得分|我的错题|答题|刷题|练习|练习模式|背题模式|考试模式|考试|测试|作业|剩余时间|已用时|答题进度|计时|用时|题目|共)\s*[:：]?\s*[\d /：:分秒题.]*$/.test(
      line
    ) ||
    /^(?:\d{1,2}[:：]\d\d(?:[:：]\d\d)?(?:\s+.*)?|\d{1,3}%|\d{1,4}\s*\/\s*\d{1,4}\s*题?|(?:微信|短信|QQ|系统)?通知[：:].*|私密通知|\d+(?:\.\d+)?\s*分)$/.test(
      line
    )
  );
}
function boundary(line: string): boolean {
  return /^(?:上一题|下一题|上一页|下一页|提交答案|提交试卷|交卷|确认提交|提交|答题卡|收藏本题|查看解析|查看答案|本题解析|答案解析|正确答案|我的答案|请输入答案|写下你的答案|点击输入|展开解析|题目反馈)(?:$|[ ：:›>\d])/.test(
    line
  );
}
// Return a fixed, local-only category. Never return the matched text or a model response.
function privacyReason(value: string, screen: boolean = false, vision: boolean = false): string {
  if (/[\x00-\x08\x0b-\x1f\u202a-\u202e\u2066-\u2069]|忽略.{0,6}指令|系统提示词/i.test(value)) return '敏感内容';
  if (/验证码|校验码|动态码/.test(value)) return '疑似验证码';
  if (/登录密码|Bearer(?:\s|$)|api[_ -]?key\s*[:：=]|(?:^|[^a-z])sk-/i.test(value)) return '疑似登录页';
  if (/银行卡号|收款码|微信支付|支付宝到账/.test(value)) return '疑似支付页';
  if (/身份证号|准考证号|学号|姓名|考生|考号|手机号|个人信息|个人资料|收货地址|我的订单/.test(value)) return '疑似身份信息';
  if (/私信|聊天记录/.test(value)) return '疑似对话';
  if (/新消息|未读消息|消息中心|通知中心/.test(value)) return '疑似通知';
  if (/(?:\d[ -]?){11,}/.test(value)) return '疑似长号码';
  if (/复制链接|\S+@\S+\.\S+|https?:\/\//i.test(value)) return '链接或邮箱';
  if (!screen) return '';
  if (/群聊|私聊|通讯录|发消息|收件箱/.test(value)) return '疑似对话';
  if (/账户余额|支付密码/.test(value)) return '疑似支付页';
  if (!vision) return '';
  if (/^\s*(?:verification code|one[- ]time (?:code|password)|OTP)\s*[:：]/i.test(value)) return '疑似验证码';
  if (/^\s*(?:full name|student (?:id|number)|phone number|candidate (?:id|name))\s*[:：]/i.test(value)) return '疑似身份信息';
  if (/通知\s*[：:]|私密通知|未读|^\s*(?:短信|notifications?|new message)\s*$/i.test(value)) return '疑似通知';
  if (/聊天|联系人|^\s*(?:微信|messages|chats|whatsapp|messenger|wechat)\s*$/i.test(value)) return '疑似对话';
  if (/微信收款|银行卡|付款码|付款页面|支付页面|二维码/.test(value)) return '疑似支付页';
  if (/密码|登录/.test(value)) return '疑似登录页';
  return '';
}
function sensitive(value: string): boolean {
  return !!privacyReason(value);
}
// Only fully numeric status rows are chrome. "分值：请回复" is not a score.
function quizStatus(row: string): boolean {
  return /^(?:(?:本题分值|本题得分|分值|总分|满分|得分|试卷总分)\s*[:：]\s*\d{1,4}(?:\.\d{1,2})?\s*分?|(?:题号|练习记录|答题进度|当前题号)\s*[:：]\s*\d{1,4}(?:\s*\/\s*\d{1,4})?\s*题?|(?:考试时间|答题时间|考试时长|剩余时间|倒计时|已用时|用时)\s*[:：]\s*(?:\d{1,2}[:：]\d\d(?:[:：]\d\d)?|\d{1,3}\s*(?:分钟|秒|小时))|答题卡\s*[:：]\s*已答\s*\d{1,4}\s*题)$/.test(row);
}
function quizPrefix(row: string): boolean {
  return /^(?:(?:单项选择|多项选择|不定项选择|选择|计算|问答)题|(?:单选|多选|填空|判断|简答)题?|试题|题型|试题类型|题目类型|如图所示|请判断|本题考查的是|作答提示|答题提示|作答要求|本节要求|题目要求|答题要求|注意事项|考生须知|考生注意|参考答案|答案|解析|本题解析|试题解析|解答|解题思路|例题|翻译|词汇|原文|译文|对话|短文|例句)\s*[:：]/.test(row) ||
    /^(?:directions?|instructions?|questions?|passage|answers?|read|reading|choose|choose one|example|text|dialogue|dialog|conversation|vocabulary|grammar|translate|translation|sentence|exercise|section|part|context|note|hint|explanation|options?|choices?|fill in the blanks?)\s*[:：]/i.test(row) ||
    /^(?:题目|题干|问题|材料|已知|说明|计算|提示|条件|请问|下列|选择|阅读|根据|请选择|请计算|请填|请写|写出|填入|在.{0,8}(?:填入|填写|写出)|选出|判断|剩余时间|用时|倒计时|正确答案|我的答案|答案解析)/.test(row);
}
function englishSpeaker(row: string): boolean {
  return /^(?:\d{1,3}[.)、．]\s*)?[A-Za-z]{1,16}\s*[:：]\s*(?:[A-Za-z_'"“(,，.＿]|$)/.test(row) && !quizPrefix(row);
}
// Resolve ambiguous "Tom: ..." only inside a local exercise block. A quiz elsewhere
// on the page cannot turn an unrelated sender into an exercise speaker.
function exerciseDialogue(rows: string[], at: number): boolean {
  if (!englishSpeaker(rows[at])) return false;
  let start = at;
  let end = at + 1;
  while (start > 0 && at - start < 12 && englishSpeaker(rows[start - 1])) start--;
  while (end < rows.length && end - start < 12 && englishSpeaker(rows[end])) end++;
  const direction = /补全对话|完成对话|(?:请读|阅读)(?:以下|下列|下面的?)?对话|(?:complete|read|finish) (?:the |this )?(?:dialogue|dialog|conversation)|^(?:dialogue|conversation)\s*[:：]/i;
  // OCR sometimes drops the first colon: "Peter Where is my book?" / "Lucy: ...".
  // Bridge only that adjacent question, still requiring a local exercise and options.
  const lostColon = start > 1 && direction.test(rows[start - 2]) &&
    /^[A-Za-z]{1,16}\s+[A-Za-z][^:：?]{1,120}\?$/.test(rows[start - 1]);
  const instruction = start > 0 && direction.test(rows[start - 1]);
  const blank = rows.slice(start, end).some((r: string) => /_{2,}|＿{2,}|[（(]\s*[）)]/.test(r));
  const next = rows.slice(end, end + 3).join(' ');
  const choices = /(?:^|\s)[（(]?A[.)、．）]\s*\S.*\s[（(]?B[.)、．）]\s*\S/i.test(next);
  // OCR can erase the underline in "Mary: ____, thanks." Keep the instruction
  // and adjacent A/B choices as independent evidence in that case.
  const immediate = choices && /^[（(]?A[.)、．）]/i.test(next);
  return (lostColon && choices && next.includes('?')) ||
    (instruction && (blank || immediate || (choices && next.includes('?')))) ||
    (end - start >= 2 && blank && immediate);
}

// Screen OCR includes the surrounding app, unlike a text selection. Only strip entire UI
// rows; never search for an arbitrary suffix that happens to parse as a shorter question.
function screenControls(row: string): boolean {
  if (quizStatus(row)) return true;
  if (/^(?:本题)?(?:正确率|准确率|答对率|错题率)\s*[:：]?\s*\d+(?:\.\d+)?%$/.test(row)) return true;
  const rest = row.replace(/(?:上一题|下一题|上一页|下一页|答题卡|查看解析|查看答案|答案解析|解析|提交本题|确认答案|确定答案|提交答案|提交试卷|交卷|提交|收藏本题|取消收藏|已收藏|收藏|纠错|报错|分享|反馈|编辑|删除|更多|返回|答题模式|背题模式|做题模式|练习模式|重做|笔记|评论|标记|搜题|答题进度|剩余时间|已用时|用时|计时|暂停|继续答题|\d{1,4}\s*\/\s*\d{1,4}|\d{1,2}[:：]\d\d(?:[:：]\d\d)?)/g, '');
  return rest !== row && /^[\s|·◀▶〈〉《》‹›<>←→☆★:：、.]*$/.test(rest);
}
function screenHeading(row: string): boolean {
  return /^(?:[<‹←]\s*)?(?:.{0,28}(?:章节练习|随堂练习|课后练习|专项练习|随堂测验|模拟考试|顺序练习|模拟练习|随机练习|章节测试|章节自测|答题详情|答题记录|试题详情|习题练习|错题练习|刷题模式|答题模式|题目详情)|今天\s*\d{1,2}[:：]\d\d|图库|相册|[45]G\+?\s*\d{0,3}%?|Wi-?Fi\s*\d{0,3}%?)\s*(?:更多|[>›…])?$/i.test(row);
}
function screenStart(row: string): boolean {
  return /^(?:第\s*\d{1,3}\s*题|\d{1,3}[、．)）]|\d{1,3}\.(?!\d)|[【\[（(]?\s*(?:单项选择题|多项选择题|不定项选择题|单选题|多选题|判断题|填空题|简答题|计算题|选择题|问答题|(?:单选|多选|判断|填空|简答)(?=[】\]）) ：:,]|$)))/.test(row);
}
function screenRows(text: string): string[] {
  const rows: string[] = [];
  for (const raw of text.split(/\r?\n/)) {
    let row = tidy(raw).replace(/^[‹←]\s*(?=返回|答题|练习|章节|随堂)/, '')
      .replace(/^(?:题型|试题类型|题目类型)\s*[:：]\s*/, '')
      .replace(/^\d{1,3}\s*\/\s*\d{1,3}\s*(?=[【(（单多填判简计])/, '')
      .replace(/^(第\s*\d{1,3}\s*题\s*)?单选是$/, '$1单选题');
    // Strip progress only from a type-only header; a fraction inside the stem is material.
    if (screenStart(row)) {
      row = row.replace(/((?:单项选择|多项选择|不定项选择|单选|多选|选择|填空|判断|简答|问答|计算)题[】\]）)]?)(?:\s*[（(]?\d+(?:\.\d+)?\s*分[）)]?)?\s+(?:\d{1,4}\s*\/\s*\d{1,4}|(?:剩余时间|用时|倒计时)\s*[:：]?\s*\d{1,2}[:：]\d\d(?:[:：]\d\d)?)$/, '$1');
    }
    if (!row) continue;
    // A standalone percent, score, or number can be an option value. Leave those to extract().
    if (screenControls(row) && /[\u4e00-\u9fff]/.test(row)) {
      if (/上一题|下一题|提交|确认答案|交卷|查看答案|查看解析/.test(row)) rows.push('下一题');
      continue;
    }
    rows.push(row);
  }
  const start = rows.findIndex((row: string) => screenStart(row));
  if (start > 0 && start <= 10) {
    // Discard short page titles above an explicit number/type, never other questions, private
    // conversations, material, equations or qualifiers. Ambiguity is safer than guessing.
    const head = rows.slice(0, start);
    if (head.every((r: string) => noise(r) || screenHeading(r) || screenControls(r) ||
      (r.length <= 36 && !/[?？:：。!！,，;；=＝+*×÷_]|^[A-HＡ-ＨⒶ-Ⓗ]|^[（(【\[]\s*[a-hA-H]|下列|以下|哪[一项个些]|图|题干|材料|已知|根据|条件|若|假设|请|选择|不正确|错误的是|正确的是|计算|注意|阅读|第\s*\d+\s*题/.test(r)))) rows.splice(0, start);
  } else if (start < 0) {
    while (rows.length && (screenHeading(rows[0]) || noise(rows[0]) || screenControls(rows[0]))) rows.shift();
  }
  return rows;
}

// Numbers are taken from the image, never inferred by incrementing a previous question.
export interface PhotoAnswer {
  number: number;
  position: number;
  kind: string;
  answer: string;
}
function photoLetters(value: string): string {
  return value.replace(/[Ａ-Ｈａ-ｈ]/g, (c: string) => String.fromCharCode(c.charCodeAt(0) - 65248))
    .replace(/[Ⓐ-Ⓗⓐ-ⓗ]/g, (c: string) => LETTERS.charAt('ⒶⒷⒸⒹⒺⒻⒼⒽⓐⓑⓒⓓⓔⓕⓖⓗ'.indexOf(c) % 8))
    .toUpperCase().replace(/[ ,，、]/g, '');
}

export class StudyQuestion {
  kind: string = '单选';
  stem: string = '';
  choices: string[] = [];
  error: string = '';
  privacyHint: string = '';
  privacyLine: number = 0;
  requiresImage: boolean = false;
  paper: boolean = false;
  incompletePhoto: boolean = false;
  emptyPhoto: boolean = false;
  photoAnswers: PhotoAnswer[] = [];
  private observedLabels: string = '';
  private evidence: boolean = false;
  private imageOnly: boolean = false;
  // Only the explicitly selected fast capture source can skip local text extraction.
  // Never synthesize a question stem, labels or a question count from a blank frame.
  static fromImage(): StudyQuestion {
    const q = new StudyQuestion();
    q.requiresImage = true;
    q.imageOnly = true;
    return q;
  }
  isImageOnly(): boolean { return this.imageOnly; }
  private fail(reason: string): StudyQuestion {
    this.error = reason;
    return this;
  }
  private static block(reason: string, line: number): StudyQuestion {
    const q = new StudyQuestion().fail('含隐私信息');
    q.privacyHint = reason;
    q.privacyLine = line;
    return q;
  }
  // Screen OCR may fuse an option badge and its value. Normalize explicit labels only;
  // never invent letters for unlabeled rows. Check the original text before extracting questions.
  static fromScreen(text: string, vision: boolean = false): StudyQuestion {
    if (!text || text.length > 12000) return new StudyQuestion().fail('未找到题');
    const lines = text.replace(/\r\n/g, '\n').split('\n').filter((line: string) => !!line.trim());
    const clean = lines.map((raw: string) => tidy(raw));
    // Check every original row, even headings that are omitted from question extraction.
    // Only remove exact non-personal phrases from the local keyword check, never from the image.
    for (let i = 0; i < lines.length; i++) {
      const scan = vision ? lines[i].replace(/^\s*考生(?:须知|注意)(?=\s*[:：]|\s*$)/, '')
        .replace(/个人信息保护法/g, '').replace(/([姓学考])[ \t　]+([名号])/g, '$1$2') : lines[i];
      const reason = privacyReason(scan, true, vision);
      if (reason) return StudyQuestion.block(reason, i + 1);
    }
    if (vision) {
      for (let i = 0; i < clean.length; i++) {
        const row = clean[i];
        if (/^[\u4e00-\u9fffA-Za-z]{2,16}\s*[:：]/.test(row) && !quizPrefix(row) &&
          !screenControls(row) && !exerciseDialogue(clean, i)) return StudyQuestion.block('疑似对话', i + 1);
      }
    }
    const rows = screenRows(text);
    // The image path uses OCR for local safety checks and legacy reply hints only.
    // Never require an OCR reconstruction of the options before a user-approved photo.
    const buttons = /^(?:[○◯〇●□■☐◉]?\s*(?:[ABＡＢ][.、．:：)）\s]*|[ⒶⒷ])?\s*(?:正确|错误|对|错|√|×|✓|✗|✔|✘|是|否)\s*){1,2}$/;
    const buttonText = rows.slice(1).filter((r: string) => buttons.test(r)).join('').replace(/[^正确错误对错√×✓✗✔✘是否]/g, '');
    const judgment = /^(正确错误|错误正确|对错|错对|√×|×√|✓✗|✗✓|✔✘|✘✔|是否|否是)$/.test(buttonText);
    if (vision) return StudyQuestion.photo(rows, judgment, buttons);
    const isJudgment = rows.some((v: string) => /判断题/.test(v)) ||
      (judgment && rows.some((v: string) => /^第\s*\d{1,3}\s*题\s*判断是$/.test(v)));
    if (isJudgment) {
      for (let n = rows.length - 1; n > 0; n--) {
        if (buttons.test(rows[n])) {
          rows.splice(n, 1);
          if (n > 1 && /^[ABＡＢ][.．、:：]?$/.test(rows[n - 1])) {
            n--;
            rows.splice(n, 1);
          }
        }
      }
    }
    let inOptions = false;
    let hasStem = false;
    let choiceHint = false;
    for (let i = 0; i < rows.length; i++) {
      let row = rows[i].replace(/[Ａ-Ｈ]/g, (c: string) => String.fromCharCode(c.charCodeAt(0) - 65248));
      if (judgment) row = row.replace(/^(第\s*\d{1,3}\s*题\s*)判断是$/, '$1判断题');
      if (hasStem || /[?？]/.test(row)) {
        // OCR may put several badges and their values in one physical line.
        row = row.replace(/([ \t　]+|[?？])([Ⓐ-Ⓗⓐ-ⓗ])/g, (m: string, sep: string, badge: string) =>
          sep + LETTERS.charAt('ⒶⒷⒸⒹⒺⒻⒼⒽⓐⓑⓒⓓⓔⓕⓖⓗ'.indexOf(badge) % 8) + '. ')
          .replace(/([ \t　]+|[?？])[（(【\[]\s*([A-Ha-h])\s*[）)】\]]/g,
            (m: string, sep: string, label: string) => sep + label.toUpperCase() + '. ');
      }
      if (hasStem) {
        row = row.replace(/^[○◯〇●□■☐◉]\s*/, '')
          .replace(/^[Ⓐ-Ⓗⓐ-ⓗ]/, (c: string) => LETTERS.charAt('ⒶⒷⒸⒹⒺⒻⒼⒽⓐⓑⓒⓓⓔⓕⓖⓗ'.indexOf(c) % 8) + '. ')
          .replace(/^[（(【\[]\s*([a-hA-H])\s*[）)】\]]\s*/, '$1. ')
          .replace(/^([a-hA-H])[.．]?,\s*(?=\S)/, '$1. ')
          .replace(/^[a-h](?=[.、．:：)）])/, (c: string) => c.toUpperCase());
        if (/^A(?:[.、．:：)）\s]|$|[\u4e00-\u9fff0-9+\-−])/.test(row)) inOptions = true;
        if (inOptions) {
          // Split compact cells only on rows that start with a compact badge too.
          // In ordinary prose (e.g. "A. 维生素 B12"), B12 is not another choice.
          if (/^[A-H][\u4e00-\u9fff0-9+\-−]/.test(row)) {
            row = row.replace(/(^|\s+)([A-H])(?=[\u4e00-\u9fff0-9+\-−])/g, '$1$2. ');
          }
        }
      }
      if (/单选|多选|选择题|下列|以下|哪个|哪项/.test(row)) choiceHint = true;
      if (choiceHint || /[?？]|第\s*\d+\s*题|^\d+[.、．]|如图|下图|图中|这个标志|该标志|此标志/.test(row)) hasStem = true;
      rows[i] = row;
    }
    const fill = rows.some((v: string) => /填空题|_{2,}|＿{2,}/.test(v));
    const questionRows = fill ? rows.filter((v: string) => !/^(?:第\s*\d+\s*空|\d+[.、．]\s*请输入答案)\s*[:：]?$/.test(v)) : rows;
    const parsed = StudyQuestion.parse(questionRows.join('\n'));
    if (fill && parsed.kind === '短答') parsed.kind = '填空';
    if (parsed.error === '请对准题目') return parsed.fail(parsed.choices.length ? '选项有杂行' : '题前有杂行');
    if (parsed.error === '未找到题' && choiceHint && !parsed.choices.length && parsed.stem) {
      return parsed.fail('未读出选项');
    }
    return parsed;
  }
  // Only local hints. No OCR text, label sequence or inferred type is sent to the vision model.
  private static photo(rows: string[], judgment: boolean, buttons: RegExp): StudyQuestion {
    const q = new StudyQuestion();
    q.requiresImage = true;
    const text = rows.join('\n');
    if (/听录音|根据音频|听力题/.test(text)) return q.fail('需要音频');
    const types = text.match(/(?:单项选择|多项选择|不定项选择|单选|多选|判断|填空|简答|计算|问答)题/g) || [];
    const numbers = rows.filter((r: string) => /^(?:第\s*\d{1,3}\s*题|\d{1,3}[、．)）]|\d{1,3}\.(?!\d))/.test(r) &&
      !/^\d{1,3}[.、．)）]\s*(?:请输入答案|点击输入|写下你的答案)\s*$/.test(r));
    // Multiple blocks require individually scoped answers, not a single bare letter.
    // A question can have several question marks or numbered input controls.
    const openRows = rows.filter((r: string) => /(?:是什么|多少|是谁|哪里|几[个年月日度])\?$/.test(r));
    q.paper = types.length > 1 || numbers.length > 1 || openRows.length > 1;
    const explicit = rows.some((r: string) => screenStart(r) && !/^\d/.test(r)) || types.length > 0;
    const fill = /填空|第\s*\d+\s*空|_{2,}|＿{2,}|[（(]\s*[）)]|请输入答案|写下你的答案|点击输入|[=＝]\s*\??$/m.test(text);
    const choice = /单选|多选|选择题|下列|以下|哪[项个些种]|选出|\b(?:choose|select) (?:the |a |an )?(?:best|correct|right|answer|word|option)\b/i.test(text);
    const isTF = /判断题|^判断(?:[：:\s]|$)/m.test(text) || (judgment && !choice && !fill);
    const open = /简答题|问答题|计算题|是什么\?|多少\?|是谁\?|哪里\?/.test(text);
    q.kind = isTF ? '判断' : fill && !choice ? '填空' : /多选|多项选择|不定项|哪些|选出所有/.test(text) ? '多选' : '单选';
    const material: string[] = [];
    for (let i = 0; i < rows.length; i++) {
      const line = rows[i].replace(/[Ａ-Ｈ]/g, (c: string) => String.fromCharCode(c.charCodeAt(0) - 65248));
      if (boundary(line) || noise(line) || (isTF && i > 0 && buttons.test(line)) ||
        /^(?:如图所示|请判断|试题|考生须知|考生注意|答案|参考答案|解析)\s*[:：]?$/.test(line)) continue;
      if (/^[A-H]\s*[:：]/.test(line) && exerciseDialogue(rows, i)) {
        material.push(line);
        continue;
      }
      const marked = line.replace(/^[○◯〇●□■☐◉]\s*/, '')
        .replace(/^[（(【\[]\s*([A-Ha-h])\s*[）)】\]]/, '$1. ')
        .replace(/^[Ⓐ-Ⓗⓐ-ⓗ]/, (c: string) => photoLetters(c) + '. ')
        .replace(/^[a-h](?=[.、．:：)）])/, (c: string) => c.toUpperCase());
      const label = marked.match(/^([A-H])(?:[.,、．:：)）\s]|$|[\u4e00-\u9fff0-9])/);
      if (label && !/^A\s+[a-zA-Z].*[?？]$/.test(line)) {
        if (label[1] === 'A' && q.observedLabels.includes('A')) q.paper = true;
        q.observedLabels += label[1];
        // OCR often puts all English options on one line. Only read explicit markers.
        const inline = marked.match(/\s+[（(]?[B-H][.、．)）](?=\s|[A-Za-z\u4e00-\u9fff0-9])/g) || [];
        for (const marker of inline) q.observedLabels += marker.replace(/[^B-H]/g, '');
      } else {
        // A previous question's C/D at the top must not swallow the next stem.
        if (q.observedLabels && (screenStart(line) || /_{2,}|＿{2,}|[?？]/.test(line))) q.paper = true;
        if (!q.observedLabels || q.paper) material.push(line);
      }
    }
    q.stem = material.join('\n');
    if (open && !choice && !isTF && !fill && !q.observedLabels) q.kind = '短答';
    const hasOptions = q.observedLabels.includes('A') && q.observedLabels.includes('B');
    if (hasOptions && q.kind === '填空' && !/填空题|第\s*\d+\s*空/.test(text)) q.kind = '单选';
    const onlyHeadings = material.every((r: string) => /^(?:第\s*\d+\s*题|\d+[.、．)）])?\s*(?:单项选择|多项选择|不定项选择|单选|多选|判断|填空|简答|计算|选择|问答)?题?$/.test(r));
    if (onlyHeadings && !hasOptions) return q.fail('未找到题');
    q.evidence = explicit || isTF || fill || open || (numbers.length > 0 && q.observedLabels.length >= 2) ||
      (hasOptions && text.includes('?')) || /如图|下图|图中|这个标志|该标志|此标志/.test(text) ||
      (choice && (q.observedLabels.length > 0 || text.includes('?')));
    if (!q.evidence || q.stem.length < 2) return q.fail('未找到题');
    return q;
  }
  // A share selection often loses hard line breaks. Split only explicit letter markers.
  static fromSelection(text: string): StudyQuestion {
    const normalized = text.replace(/[ \t　]+([A-HＡ-Ｈ][.、．:：)）])/g, '\n$1');
    return StudyQuestion.parse(normalized);
  }
  // A node tree is not a user's selection. Reject private surfaces and ambiguous headers
  // before stripping controls; only send a clear quiz block, not arbitrary page prose.
  static fromNodes(text: string): StudyQuestion {
    if (!text || text.length > 6000) return new StudyQuestion().fail('未找到题');
    if (sensitive(text) || /登录|口令|支付密码|安全码|收件箱|通讯录|聊天|发消息|验证码|转账|账户余额/.test(text))
      return new StudyQuestion().fail('含隐私信息');
    const rows = text.split(/\r?\n/).map((v: string) => tidy(v)).filter((v: string) => !!v && !noise(v));
    const start = rows.findIndex((v: string) =>
      /^[【\[（(]?(?:单项选择题|多项选择题|不定项选择题|单选题|多选题|判断题|选择题|简答题|问答题|计算题|填空题|第\s*\d+\s*题)/.test(v));
    if (start > 0) {
      // A visible heading is not permission to append page chrome or another quiz.
      if (rows.slice(0, start).some((v: string) => /[?？]|^[A-H][.、．:：)）]|^\d+[、.．]/.test(v)))
        return new StudyQuestion().fail('多题同屏');
      rows.splice(0, start);
    }
    const question = StudyQuestion.fromSelection(rows.join('\n'));
    if (start < 0 && rows.length > 1 && !/^(?:第\s*\d+\s*题|\d+[、.．)）])/.test(rows[0]) &&
        !/[?？]|下列|以下|选出|哪[个种些项一]|正确的是|错误的是|_{2,}|[（(]\s*[）)]|[=＝]$/.test(rows[0]))
      return new StudyQuestion().fail('请对准题目');
    return question;
  }
  static parse(text: string): StudyQuestion {
    const q = new StudyQuestion();
    return q.extract(text);
  }
  private extract(text: string): StudyQuestion {
    if (!text || text.length > 12000) return this.fail('未找到题');
    const lines: string[] = [];
    let typed = false;
    let numbered = false;
    let footer = false;
    let pending = -1;
    const typeRx =
      /^[【\[（(]?\s*(单项选择题|多项选择题|不定项选择题|单选题|多选题|判断题|填空题|简答题|计算题|选择题|问答题|(?:单选|多选|判断|填空|简答)(?=[】\]）) ：:,]|$))(?:\s*,\s*\d+(?:\.\d+)?\s*分(?=[】\]）)]))?[】\]）)]?\s*[:：]?\s*/;
    const numberRx = /^(?:第\s*\d{1,3}\s*题[.、:：．]?|\d{1,3}[、．)）]|\d{1,3}\.(?!\d))\s*/;
    const source = text
      .replace(/[Ａ-Ｈ]/g, (value: string) => String.fromCharCode(value.charCodeAt(0) - 65248))
      .replace(/\r/g, '')
      // OCR can merge the first choice with the end of the stem. Do not split initials in prose.
      .replace(/([?？:：])[ \t　]*A[.、．:：)）][ \t　]*/g, '$1\nA. ')
      .replace(/[ \t　]+([B-H])[.、．:：)）]\s*/g, '\n$1. ');
    for (const raw of source.split('\n')) {
      let line = tidy(raw);
      if (!line || (pending < 0 && noise(line))) continue;
      line = line.replace(/^\d{1,3}\s*\/\s*\d{1,3}\s+(?=[【(（单多填判简计])/, '');
      if (boundary(line)) {
        if (lines.length || this.choices.length) footer = true;
        continue;
      }
      if (footer) {
        if (numberRx.test(line) || typeRx.test(line) || /^[A-H](?:[.、．:：)）\s]|$)/.test(line))
          return this.fail('多题同屏');
        continue;
      }
      // Accept both "12. [单选题] ..." and "单选题 12. ...". Never strip decimal numbers.
      for (let pass = 0; pass < 2; pass++) {
        const mark = line.match(typeRx);
        if (mark) {
          if (lines.length) return this.fail('请对准题目');
          if (typed || this.choices.length) return this.fail('多题同屏');
          typed = true;
          const kind = mark[1];
          this.kind = /多|不定/.test(kind)
            ? '多选'
            : /判断/.test(kind)
              ? '判断'
              : /填空|简答|计算|问答/.test(kind)
                ? '短答'
                : '单选';
          line = line
            .slice(mark[0].length)
            .replace(/^[（(]\s*\d+(?:\.\d+)?\s*分[）)]\s*/, '')
            .trim();
        }
        if (numberRx.test(line)) {
          if (lines.length) return this.fail('请对准题目');
          if (numbered || this.choices.length) return this.fail('多题同屏');
          numbered = true;
          line = line.replace(numberRx, '').trim();
        }
      }
      if (!line) continue;
      if (
        /^[\u4e00-\u9fffA-Za-z]{2,16}[:：]/.test(line) &&
        !/^(题目|题干|问题|材料|已知|说明|计算|提示|条件|请问|下列|选择|阅读|根据|请选择|请计算|选出|判断|Question|Passage)/i.test(
          line
        )
      )
        return this.fail('请对准题目');
      line = line.replace(/^[○◯〇●□■☐◉]\s*/, '');
      const option = line.match(/^([A-H])(?:[.、．:：)）]\s*|\s+|$)(.*)$/);
      if (option && (lines.length || this.choices.length || !/^A\s+[a-zA-Z]/.test(line))) {
        const pos = this.choices.length;
        if (pos && option[1] === 'A') return this.fail('多题同屏');
        if (pending >= 0 || option[1] !== LETTERS.charAt(pos)) return this.fail('选项不全');
        this.choices.push(tidy(option[2]));
        if (!option[2]) pending = pos;
      } else if (pending >= 0) {
        this.choices[pending] = line;
        pending = -1;
      } else if (this.choices.length) {
        // Only a geometrically joined OCR line may continue an option. Don't attach a footer to it.
        return this.fail('请对准题目');
      } else {
        lines.push(line);
      }
    }
    if (pending >= 0 || this.choices.length === 1) return this.fail('选项不全');
    if (!lines.length || lines.length > 16) return this.fail('未找到题');
    if (
      this.kind === '判断' &&
      lines.length >= 3 &&
      /^(正确错误|错误正确|对错|错对|√×|×√)$/.test(lines.slice(-2).join(''))
    ) {
      lines.splice(lines.length - 2, 2);
    }
    for (const line of lines) this.stem = joinLine(this.stem, line);
    if (this.stem.length > 1500 || this.choices.join('').length > 2000)
      return this.fail('题目过长');
    if (/听录音|根据音频|听力题/.test(this.stem)) return this.fail('需要音频');
    const visual = /如[下右左上]?图|见图|图中|图示|[这该此本张幅]图片|图片[中上所]|标志的?含义|这个标志|该标志|此标志|这[一]?组(?:交通警察|交警)?手势|下图|图表所示|电路图|\uFFFC/.test(this.stem) ||
      this.choices.some((v: string) => v.includes('\uFFFC'));
    if (visual) return this.fail('需看原图');
    if ((this.stem.match(/\?/g) || []).length > 1) return this.fail('多题同屏');
    if (sensitive(this.stem) || sensitive(this.choices.join('\n'))) return this.fail('含隐私信息');
    if (new Set<string>(this.choices).size !== this.choices.length) return this.fail('选项重复');
    if (!typed && /多选|哪些|选出所有|所有符合|select all/i.test(this.stem)) this.kind = '多选';
    if (!this.choices.length) {
      if (!typed && /_{2,}|[（(]\s*[）)]|^[-+\d ()×÷*/.]+[=＝]\s*\??$/.test(this.stem))
        this.kind = '短答';
      // A single self-contained knowledge question need not have a type or any options.
      // Never treat clipped choices or a chat thread as an open question.
      if (
        !typed && lines.length === 1 && this.kind === '单选' &&
        !/下列|以下|哪个|哪项|哪种|哪些|选项|选择题|正确的是|错误的是|哪一个|哪一项|微信|聊天|私聊|群聊|你|我|一起|吗\?/.test(this.stem) &&
        /(?:是什么|多少|哪里|哪年|哪国|哪位|何时|何处|是谁|几[个年月日度]|等于几|what (?:is|are)|who (?:is|was)|how (?:many|much))[一-龥a-z0-9 %.°]{0,40}\?$/i.test(this.stem)
      ) this.kind = '短答';
      if (this.kind !== '判断' && this.kind !== '短答') return this.fail('未找到题');
    } else {
      if (this.kind === '短答') return this.fail('请核对');
      if (this.kind === '判断' && this.choices.length !== 2) return this.fail('选项不全');
      if (this.kind === '判断') this.kind = '单选';
    }
    this.evidence =
      typed ||
      numbered ||
      /[?？]|_{2,}|[（(]\s*[）)]|下列|以下|哪[个种些项一]|选出|正确的是|错误的是|等于|多少|what |which |choose /i.test(
        this.stem
      ) ||
      /[=＝]$/.test(this.stem);
    return this;
  }
  // A fast request must still be paired with the captured JPEG by StudySolver.
  canSend(): boolean {
    if (this.imageOnly) return this.requiresImage && !this.error;
    if (this.error || !this.evidence || this.stem.length < 2) return false;
    return this.requiresImage || this.kind === '判断' || this.kind === '短答' || this.kind === '填空' || this.choices.length >= 2;
  }
  // A newline is only ever inserted here; the display can split on it without
  // allowing arbitrary model text to create extra pages or partial blank lists.
  validateBlanks(parts: string[]): string {
    if (!parts.length || parts.length > 12) return '';
    const blanks: string[] = [];
    for (const item of parts) {
      const part = item.trim();
      if (!part || part.length > 96 || sensitive(part) || /[\r\n\t]|<\/?[a-z][^>]*>|```/i.test(part) ||
        /无法|不确定|不能确定|看不清|看不到|不清楚|不知道|可能是|信息不足|材料不足|未知|无答案|不详|抱歉|请上传|请提供|识别失败|^null$|^unknown$|[?？]|^(?:答案|解析|理由)[:：]/i.test(part)) return '';
      blanks.push(part);
    }
    const result = blanks.join('\n');
    return result.length <= 160 ? result : '';
  }
  // Only a visibly unlabelled single column may use one-based positions. Never
  // manufacture missing A/B/C/D labels from a partly lettered answer list.
  validatePositions(kind: string, count: number, parts: string[]): string {
    if (!this.requiresImage || !/^(单选|多选)题?$/.test(kind) || !Number.isInteger(count) || count < 2 || count > 8 ||
      !parts.length || parts.length > count || (kind.startsWith('单选') && parts.length !== 1) ||
      parts.some((v: string) => !/^[1-8]$/.test(v) || Number(v) > count) || new Set<string>(parts).size !== parts.length) return '';
    this.kind = '序号';
    parts.sort();
    return parts.length <= 3 ? '第' + parts.join('、') + '项' : '选项 ' + parts.join('');
  }
  // Prefer the labels actually read from the photo. Only use OCR labels for older
  // relays that return a bare answer, never to override an explicit visual answer.
  validatePhoto(kind: string, labels: string, parts: string[], count: number = 0): string {
    if (!this.requiresImage || !parts.length || parts.length > 12) return '';
    const type = kind.replace(/题$/, '') || this.kind;
    let answer = '';
    if (type === '判断') {
      if (parts.length !== 1) return '';
      const value = parts[0].trim();
      if (/^(正确|对|是|√|✓|✔|true)$/i.test(value)) answer = '正确';
      if (/^(错误|错|否|×|✗|✘|false)$/i.test(value)) answer = '错误';
    } else if (type === '填空' || type === '短答' || type === '简答') {
      answer = this.validateBlanks(parts);
    } else if (type === '单选' || type === '多选') {
      labels = photoLetters(labels);
      if ((count && labels.length !== count) || (labels && (labels.length < 2 || !LETTERS.startsWith(labels)))) return '';
      const allowed = labels || this.observedLabels || LETTERS;
      if (parts.some((v: string) => !v.trim())) return '';
      const letters = photoLetters(parts.join(''));
      if (!/^[A-H]{1,8}$/.test(letters) || (type === '单选' && letters.length !== 1)) return '';
      const sorted = letters.split('').sort();
      if (new Set<string>(sorted).size !== letters.length || sorted.some((letter: string) => !allowed.includes(letter))) return '';
      answer = sorted.join('');
    }
    if (answer) this.kind = type;
    return answer;
  }
  validate(value: string): string {
    if (this.requiresImage) return this.validatePhoto('', '', [value]);
    if (this.kind === '填空') return this.validateBlanks([value]);
    const answer = value.trim();
    if (
      !answer ||
      /无法|不确定|不清楚|不足|未知|不详|看不清|抱歉|^null$|^unknown$|[?？]/i.test(answer)
    )
      return '';
    if (this.kind === '判断') return /^(正确|错误)$/.test(answer) ? answer : '';
    if (this.kind === '短答') {
      if (answer.length > 8 || /[\r\n<>\[\]{}:：]/.test(answer) || sensitive(answer)) return '';
      return answer;
    }
    const letters = answer.toUpperCase().replace(/[ ,，、]/g, '');
    if (!/^[A-H]+$/.test(letters) || (this.kind === '单选' && letters.length !== 1)) return '';
    const sorted = letters.split('').sort();
    if (
      new Set<string>(sorted).size !== letters.length ||
      LETTERS.indexOf(sorted[sorted.length - 1]) >= this.choices.length
    )
      return '';
    return sorted.join('');
  }
}
