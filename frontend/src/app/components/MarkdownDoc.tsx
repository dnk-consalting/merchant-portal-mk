import React from 'react';
import Markdown, { type Components } from 'react-markdown';
import remarkGfm from 'remark-gfm';
import {
  Box,
  Divider,
  Link,
  Table,
  TableBody,
  TableCell,
  TableContainer,
  TableHead,
  TableRow,
  Typography
} from '@mui/material';

export interface DocHeading {
  id: string;
  level: 2 | 3;
  title: string;
}

/** Якорь заголовка — номер его строки: оглавление и разметка считают его одинаково, слаги не нужны. */
const headingId = (line: number) => `doc-line-${line}`;

/** Заголовки второго и третьего уровня вне блоков кода. */
export const docHeadings = (source: string): DocHeading[] => {
  const headings: DocHeading[] = [];
  let inFence = false;
  source.split('\n').forEach((text, index) => {
    if (/^\s*```/.test(text)) {
      inFence = !inFence;
      return;
    }
    const match = inFence ? null : /^(#{2,3})\s+(.+?)\s*$/.exec(text);
    if (match) {
      headings.push({
        id: headingId(index + 1),
        level: match[1].length === 2 ? 2 : 3,
        title: match[2].replace(/[*`]/g, '')
      });
    }
  });
  return headings;
};

const idOf = (node: { position?: { start: { line: number } } } | undefined) =>
  node?.position ? headingId(node.position.start.line) : undefined;

const JSON_TOKEN = /("(?:\\.|[^"\\])*")(\s*:)?|\b(?:true|false|null)\b|-?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?/g;

/** Раскраска JSON: ключи, строки, числа и литералы; остальной текст остаётся как есть. */
const highlightJson = (text: string): React.ReactNode[] => {
  const nodes: React.ReactNode[] = [];
  let last = 0;
  for (const match of text.matchAll(JSON_TOKEN)) {
    const index = match.index ?? 0;
    const [token, str, colon] = match;
    if (index > last) nodes.push(text.slice(last, index));
    const kind = str ? (colon ? 'key' : 'string') : /^[tfn]/.test(token) ? 'literal' : 'number';
    nodes.push(<span key={index} className={`json-${kind}`}>{str ?? token}</span>);
    if (colon) nodes.push(colon);
    last = index + token.length;
  }
  if (last < text.length) nodes.push(text.slice(last));
  return nodes;
};

// Отступ сверху, чтобы заголовок после перехода из оглавления не уходил под шапку.
const anchorSx = { scrollMarginTop: 88 };

const components: Components = {
  h1: ({ children }) => (
    <Typography variant="h5" component="h1" sx={{ fontWeight: 600, mb: 2 }}>{children}</Typography>
  ),
  h2: ({ node, children }) => (
    <Typography id={idOf(node)} variant="h6" component="h2" sx={{ fontWeight: 600, mt: 4, mb: 1.5, ...anchorSx }}>
      {children}
    </Typography>
  ),
  h3: ({ node, children }) => (
    <Typography id={idOf(node)} variant="subtitle1" component="h3" sx={{ fontWeight: 600, mt: 3, mb: 1, ...anchorSx }}>
      {children}
    </Typography>
  ),
  h4: ({ children }) => (
    <Typography variant="subtitle2" component="h4" sx={{ fontWeight: 600, mt: 2, mb: 1 }}>{children}</Typography>
  ),
  p: ({ children }) => <Typography variant="body2" sx={{ mb: 1.5, lineHeight: 1.7 }}>{children}</Typography>,
  a: ({ href, children }) => (
    <Link href={href} target="_blank" rel="noopener noreferrer">{children}</Link>
  ),
  ul: ({ children }) => <Box component="ul" sx={{ pl: 3, mt: 0, mb: 1.5 }}>{children}</Box>,
  ol: ({ children }) => <Box component="ol" sx={{ pl: 3, mt: 0, mb: 1.5 }}>{children}</Box>,
  li: ({ children }) => (
    <Typography component="li" variant="body2" sx={{ mb: 0.5, lineHeight: 1.7 }}>{children}</Typography>
  ),
  blockquote: ({ children }) => (
    <Box
      component="blockquote"
      sx={{
        m: 0, mb: 2, px: 2, py: 1.5, borderLeft: 4, borderColor: 'primary.main', borderRadius: 1, bgcolor: 'action.hover',
        '& > :last-child': { mb: 0 }
      }}
    >
      {children}
    </Box>
  ),
  hr: () => <Divider sx={{ my: 3 }} />,
  pre: ({ children }) => (
    <Box
      component="pre"
      sx={{
        m: 0, mb: 2, p: 2, overflowX: 'auto', borderRadius: 1, bgcolor: 'action.hover',
        fontSize: 13, lineHeight: 1.5,
        '& code': { p: 0, bgcolor: 'transparent', fontSize: 'inherit' },
        // Цвета — токенами темы: читаются и на светлой, и на тёмной схеме.
        '& .json-key': { color: 'text.primary' },
        '& .json-string': { color: 'success.main' },
        '& .json-number, & .json-literal': { color: 'primary.main' }
      }}
    >
      {children}
    </Box>
  ),
  code: ({ className, children }) => (
    <Box
      component="code"
      sx={{ px: 0.5, py: 0.25, borderRadius: 0.5, bgcolor: 'action.hover', fontFamily: 'monospace', fontSize: '0.875em' }}
    >
      {className === 'language-json' && typeof children === 'string' ? highlightJson(children) : children}
    </Box>
  ),
  table: ({ children }) => (
    <TableContainer sx={{ mb: 2, border: 1, borderColor: 'divider', borderRadius: 1 }}>
      <Table size="small">{children}</Table>
    </TableContainer>
  ),
  thead: ({ children }) => <TableHead sx={{ bgcolor: 'action.hover' }}>{children}</TableHead>,
  tbody: ({ children }) => <TableBody>{children}</TableBody>,
  tr: ({ children }) => <TableRow>{children}</TableRow>,
  th: ({ children }) => <TableCell sx={{ fontWeight: 600, whiteSpace: 'nowrap' }}>{children}</TableCell>,
  td: ({ children }) => <TableCell sx={{ verticalAlign: 'top' }}>{children}</TableCell>,
  // Картинки не показываем: страница портала не ходит на чужие адреса.
  img: () => null
};

/** HTML внутри markdown не исполняется: rehype-raw не подключать. */
export const MarkdownDoc: React.FC<{ source: string }> = ({ source }) => (
  <Markdown remarkPlugins={[remarkGfm]} components={components}>{source}</Markdown>
);
