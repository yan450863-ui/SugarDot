package redact

import (
	"slices"
	"strings"
	"sync/atomic"
	"unicode/utf8"

	"github.com/yetone/magpie/internal/lazyre"
)

// A request owns these counters. No text or tokens are retained here.
type MobileMetrics struct {
	Tokens, Reused, Lookups, Hits atomic.Int64
	Model, Fallback               atomic.Bool
}

func (m *MobileMetrics) replacement(reused bool) {
	if m == nil {
		return
	}
	m.Tokens.Add(1)
	if reused {
		m.Reused.Add(1)
	}
}

const mobileSep = `["']?[ \t　]*(?:[:：=]|是|为)?[ \t　]*["']?`
const street = `([\p{Han}A-Za-z0-9-]{2,48}(?:路|街|巷|弄|村|小区|大道)[\p{Han}A-Za-z0-9-]{1,26}(?:号|栋|幢|楼|室|单元|层))`

var mobileRules = func() [3][]rule {
	light := append(slices.Clip(rules), rule{kind: "SECRET", re: lazyre.New(`(?i:验证码|校验码|动态码|短信码|一次性密码|\botp\b|\bverification[ _-]*code\b)` + mobileSep + `(?:#\s*)?([0-9]{4,8}|[0-9]{3}[ -][0-9]{3})`), bound: alnum, at: completeCode})
	balanced := append(slices.Clip(light),
		rule{kind: "PERSON", cat: catPersonal, re: lazyre.New(`(?:姓名|联系人|收件人|收货人)` + mobileSep + `([\p{Han}]{2,4})`), at: mobileName},
		rule{kind: "ADDRESS", cat: catPersonal, re: lazyre.New(`(?:地址|住址|收货地)` + mobileSep + street)},
		rule{kind: "ACCOUNT", cat: catPersonal, re: lazyre.New(`(?:账号|帐号|账户|微信号|QQ号)` + mobileSep + `([A-Za-z0-9][A-Za-z0-9_.-]{4,31})`), bound: alnum + "_.-@", ok: func(v string) bool { return strings.ContainsAny(v, "0123456789") && !strings.Contains(v, "{{") }},
	)
	strict := append(slices.Clip(balanced),
		rule{kind: "PERSON", cat: catPersonal, re: lazyre.New(`(?:我叫|他叫|她叫|名叫|我的名字是)[ \t]*([\p{Han}]{2,4})`), at: mobileName},
		rule{kind: "ADDRESS", cat: catPersonal, re: lazyre.New(`(?:住在|住址在|寄到|送到|家在)[ \t]*` + street)},
	)
	return [3][]rule{light, balanced, strict}
}()

func completeCode(s string, a, b int) bool {
	return b == len(s) || !isWordByte(s[b])
}

func mobileName(s string, a, b int) bool {
	r, _ := utf8.DecodeRuneInString(s[a:b])
	if !isSurname[r] && !startsAny(s[a:b], zhCompound) {
		return false
	}
	if b < len(s) {
		next, _ := utf8.DecodeRuneInString(s[b:])
		if next >= '一' && next <= '鿿' {
			return false
		}
	}
	return !zhWordShaped(s[a:b])
}
