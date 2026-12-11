import React, { useMemo, useRef, useState } from 'react';
import { useSearchParams } from 'react-router';
import { Accordion, AccordionDetails, AccordionSummary, Box, Link, Paper, Tab, Tabs, Typography } from '@mui/material';
import { ExpandMore as ExpandMoreIcon } from '@mui/icons-material';
import linksDoc from '@docs/pay-by-link-api.md?raw';
import nonPspDoc from '@docs/non-psp-api.md?raw';
import { useLanguage } from '../context/LanguageContext';
import { MarkdownDoc, docHeadings } from '../components/MarkdownDoc';

type DocsTab = 'links' | 'non-psp';

// Раздел без текста сюда не добавлять: пустых вкладок в портале нет.
const SOURCES: Record<DocsTab, string> = {
  links: linksDoc,
  'non-psp': nonPspDoc
};

export const DocsPage: React.FC = () => {
  const { tObj, language } = useLanguage();
  // Вкладка хранится в адресе. Запись истории заменяем, чтобы «назад» уводил со страницы.
  const [searchParams, setSearchParams] = useSearchParams();
  const tab: DocsTab = searchParams.get('tab') === 'non-psp' ? 'non-psp' : 'links';
  const handleTabChange = (_: React.SyntheticEvent, value: DocsTab) => {
    setSearchParams(prev => {
      const next = new URLSearchParams(prev);
      if (value === 'links') next.delete('tab');
      else next.set('tab', value);
      return next;
    }, { replace: true });
  };

  const source = SOURCES[tab];
  const headings = useMemo(() => docHeadings(source), [source]);

  // На узком экране оглавление сложено над текстом.
  const [contentsOpen, setContentsOpen] = useState(false);
  const pendingAnchor = useRef<string | null>(null);
  const scrollToAnchor = (id: string) =>
    document.getElementById(id)?.scrollIntoView({ behavior: 'smooth', block: 'start' });
  const scrollTo = (id: string) => (event: React.MouseEvent) => {
    event.preventDefault();
    if (contentsOpen) {
      // Сначала сворачиваем оглавление: иначе текст сдвигается под прокруткой и она промахивается.
      pendingAnchor.current = id;
      setContentsOpen(false);
    } else {
      scrollToAnchor(id);
    }
  };
  const scrollToPending = () => {
    if (pendingAnchor.current) scrollToAnchor(pendingAnchor.current);
    pendingAnchor.current = null;
  };

  const contentsLinks = headings.map(heading => (
    <Link
      key={heading.id}
      href={`#${heading.id}`}
      onClick={scrollTo(heading.id)}
      underline="hover"
      color={heading.level === 2 ? 'text.primary' : 'text.secondary'}
      variant="body2"
      sx={{ display: 'block', py: 0.5, pl: heading.level === 2 ? 0 : 2 }}
    >
      {heading.title}
    </Link>
  ));

  return (
    <Box>
      <Box sx={{ mb: 2 }}>
        <Typography variant="h4" sx={{ fontWeight: 600, mb: 0.5 }}>
          {tObj.docs.title}
        </Typography>
        <Typography variant="body1" color="text.secondary">
          {tObj.docs.subtitle}
          {language !== 'en' && ` ${tObj.docs.englishOnly}`}
        </Typography>
      </Box>

      <Tabs value={tab} onChange={handleTabChange} sx={{ mb: 3, borderBottom: 1, borderColor: 'divider' }}>
        <Tab value="links" id="docs-tab-links" aria-controls="docs-panel" label={tObj.docs.tabs.links} sx={{ minHeight: 48 }} />
        <Tab value="non-psp" id="docs-tab-non-psp" aria-controls="docs-panel" label={tObj.docs.tabs.nonPsp} sx={{ minHeight: 48 }} />
      </Tabs>

      <Accordion
        elevation={0}
        disableGutters
        expanded={contentsOpen}
        onChange={(_, expanded) => setContentsOpen(expanded)}
        slotProps={{ transition: { onExited: scrollToPending } }}
        sx={{ display: { xs: 'block', lg: 'none' }, mb: 2, border: 1, borderColor: 'divider', borderRadius: 2, '&::before': { display: 'none' } }}
      >
        <AccordionSummary expandIcon={<ExpandMoreIcon />}>
          <Typography variant="subtitle2">{tObj.docs.contents}</Typography>
        </AccordionSummary>
        <AccordionDetails sx={{ pt: 0 }}>
          <Box component="nav" aria-label={tObj.docs.contents}>{contentsLinks}</Box>
        </AccordionDetails>
      </Accordion>

      <Box sx={{ display: 'flex', alignItems: 'flex-start', gap: 3 }}>
        <Paper
          elevation={0}
          role="tabpanel"
          id="docs-panel"
          aria-labelledby={`docs-tab-${tab}`}
          sx={{ flex: 1, minWidth: 0, p: { xs: 2, md: 4 }, border: 1, borderColor: 'divider', borderRadius: 2 }}
        >
          {/* key: при смене вкладки документ монтируется заново и прокрутка не остаётся от прежнего. */}
          <MarkdownDoc key={tab} source={source} />
        </Paper>

        <Box
          component="nav"
          aria-label={tObj.docs.contents}
          sx={{
            display: { xs: 'none', lg: 'block' },
            width: 280, flexShrink: 0, position: 'sticky', top: 88,
            maxHeight: 'calc(100vh - 112px)', overflowY: 'auto'
          }}
        >
          <Typography variant="overline" color="text.secondary">{tObj.docs.contents}</Typography>
          {contentsLinks}
        </Box>
      </Box>
    </Box>
  );
};
