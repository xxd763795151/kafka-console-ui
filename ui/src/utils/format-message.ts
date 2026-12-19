// 仅用 JSON.parse 校验语法，直接为原始标记添加缩进，保留大整数、重复键和转义。
export function formatMessageJson(source: string): string | undefined {
  try {
    JSON.parse(source);
  } catch {
    return undefined;
  }

  let depth = 0;
  const line = () => "\n" + "  ".repeat(Math.min(depth, 32));
  return source.replace(/"(?:\\.|[^"\\])*"|\{\s*\}|\[\s*\]|\s+|[{}[\],:]/g, token => {
    switch (token[0]) {
      case '"': return token;
      case "{":
      case "[":
        if (token.length > 1) {
          return token[0] + token.at(-1);
        }
        depth++;
        return token + line();
      case "}":
      case "]":
        depth--;
        return line() + token;
      case ",": return "," + line();
      case ":": return ": ";
      default: return "";
    }
  });
}

// 只切分已经校验和缩进的 JSON。由 Vue 渲染文本节点，消息内容不作为 HTML 解析。
export function jsonTokens(formatted: string) {
  const parts: { type: string; text: string }[] = [];
  const token = /"(?:\\.|[^"\\])*"|true|false|null|-?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?/g;
  let from = 0;
  for (const match of formatted.matchAll(token)) {
    const text = match[0];
    parts.push({ type: "", text: formatted.slice(from, match.index) });
    from = match.index + text.length;
    const type = text.startsWith('"') ? (formatted[from] === ":" ? "property" : "string") : "literal";
    parts.push({ type, text });
    // 限制大数组生成的 DOM 节点数，剩余文本依然完整展示和复制。
    if (parts.length >= 5000) {
      break;
    }
  }
  parts.push({ type: "", text: formatted.slice(from) });
  return parts;
}
