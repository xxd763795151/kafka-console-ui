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
