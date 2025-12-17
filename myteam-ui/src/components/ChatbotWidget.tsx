import React from 'react';
import { sendChatMessage, getChatHistory } from '../services/chatbot';
import { useAuth } from '../services/auth';
import PersonIcon from '@mui/icons-material/Person';
import SmartToyIcon from '@mui/icons-material/SmartToy';

const containerStyle: React.CSSProperties = {
  position: 'fixed',
  right: 20,
  bottom: 20,
  width: 320,
  maxHeight: 480,
  boxShadow: '0 2px 12px rgba(0,0,0,0.2)',
  borderRadius: 12,
  background: '#fff',
  overflow: 'hidden',
  zIndex: 1000,
};

const headerStyle: React.CSSProperties = {
  background: '#2f6db2', color: '#fff', padding: '10px 12px', fontWeight: 600
};

const messagesStyle: React.CSSProperties = {
  padding: 10,
  height: 320,
  overflowY: 'auto'
};

const inputBarStyle: React.CSSProperties = {
  display: 'flex', gap: 8, padding: 10, borderTop: '1px solid #e0e0e0'
};

const bubbleUser: React.CSSProperties = {
  background: '#e8f0fe', padding: '8px 10px', borderRadius: 8, margin: '6px 0', alignSelf: 'flex-end'
};

const bubbleBot: React.CSSProperties = {
  background: '#f5f5f5', padding: '8px 10px', borderRadius: 8, margin: '6px 0', alignSelf: 'flex-start'
};

const rowStyle: React.CSSProperties = { display: 'flex', alignItems: 'flex-start', gap: 8 };
const iconUserStyle: React.CSSProperties = { color: '#2f6db2' };
const iconBotStyle: React.CSSProperties = { color: '#555' };
const timestampStyle: React.CSSProperties = { fontSize: '0.7rem', color: '#777', marginTop: 4 };

const ChatbotWidget: React.FC = () => {
  const { user } = useAuth();
  const [open, setOpen] = React.useState(true);
  const [messages, setMessages] = React.useState<{ role: 'user'|'bot'; text: string; at?: string }[]>([]);
  const [text, setText] = React.useState('');
  const [loading, setLoading] = React.useState(false);
  const scrollerRef = React.useRef<HTMLDivElement | null>(null);

  React.useEffect(() => {
    if (!user || !user.isAuthenticated) return;
    getChatHistory().then(h => {
      setMessages(h.map((m: any) => ({ role: m.role, text: m.text, at: m.at })));
      setTimeout(() => scrollerRef.current?.scrollTo({ top: scrollerRef.current.scrollHeight, behavior: 'smooth' }), 50);
    }).catch(() => {});
  }, [user?.email]);

  React.useEffect(() => {
    setTimeout(() => scrollerRef.current?.scrollTo({ top: scrollerRef.current.scrollHeight, behavior: 'smooth' }), 30);
  }, [messages.length]);

  if (!user || !user.isAuthenticated) return null;

  const send = async () => {
    const q = text.trim();
    if (!q) return;
    const now = new Date().toISOString();
    setMessages(prev => [...prev, { role: 'user', text: q, at: now }]);
    setText('');
    setLoading(true);
    try {
      const resp = await sendChatMessage(q);
      const reply = resp.reply || 'Done.';
      const items = Array.isArray(resp.items) ? resp.items : [];
      const botNow = new Date().toISOString();
      setMessages(prev => [...prev, { role: 'bot', text: reply, at: botNow }]);
      if (items.length > 0) {
        const looksLikeRecognition = !!items[0].recognitionTypeName || (!!items[0].senderName && !!items[0].recipientName);
        const looksLikeEmployee = !!items[0].email || !!items[0].firstName || (!!items[0].role && !items[0].recognitionTypeName);
        let formatted = '';
        if (looksLikeEmployee && !looksLikeRecognition) {
          formatted = items.map((it: any) => {
            const name = [it.firstName, it.lastName].filter(Boolean).join(' ') || '-';
            const role = it.role || '-';
            const email = it.email || '-';
            const unit = (it.unitId ?? '-') + '';
            const mgr = (it.managerId ?? '-') + '';
            const joined = it.joiningDate || '-';
            return `#${it.id} • ${name} • ${role}\nEmail: ${email} • Unit: ${unit} • Manager: ${mgr}\nJoined: ${joined}`;
          }).join('\n\n');
        } else {
          formatted = items.map((it: any) => {
            const date = it.sentAt ? new Date(it.sentAt).toLocaleString() : '-';
            return `#${it.id} • ${it.recognitionTypeName || '-'} • ${it.awardPoints || 0} pts\nFrom: ${it.senderName || '-'} → To: ${it.recipientName || '-'}\nStatus: ${it.approvalStatus || '-'} • Date: ${date}\nMessage: ${it.message || '-'}`;
          }).join('\n\n');
        }
        const botNow2 = new Date().toISOString();
        setMessages(prev => [...prev, { role: 'bot', text: formatted, at: botNow2 }]);
      }
    } catch (e) {
      const botErrNow = new Date().toISOString();
      setMessages(prev => [...prev, { role: 'bot', text: 'Sorry, the chatbot is unavailable right now.', at: botErrNow }]);
    } finally {
      setLoading(false);
    }
  };

  const clearLocal = () => {
    setMessages([]);
  };

  return (
    <div style={containerStyle}>
      <div style={headerStyle} onClick={() => setOpen(o => !o)}>{open ? 'Chatbot' : 'Chatbot (click to open)'}</div>
      {open && (
        <div>
          <div ref={scrollerRef} style={messagesStyle}>
            <div style={{ display: 'flex', flexDirection: 'column' }}>
              {messages.map((m, idx) => (
                <div key={idx} style={rowStyle}>
                  {m.role === 'bot' && <SmartToyIcon fontSize="small" style={iconBotStyle} />}
                  <div style={m.role === 'user' ? bubbleUser : bubbleBot}>
                    {m.text}
                    {m.at && <div style={timestampStyle}>{new Date(m.at).toLocaleString()}</div>}
                  </div>
                  {m.role === 'user' && <PersonIcon fontSize="small" style={iconUserStyle} />}
                </div>
              ))}
              {loading && (
                <div style={rowStyle}>
                  <SmartToyIcon fontSize="small" style={iconBotStyle} />
                  <div style={bubbleBot}>Thinking…</div>
                </div>
              )}
            </div>
          </div>
          <div style={inputBarStyle}>
            <input
              type="text"
              placeholder="Ask: Show all pending recognitions or list all the employees…"
              value={text}
              onChange={e => setText(e.target.value)}
              onKeyDown={e => { if (e.key === 'Enter') send(); }}
              style={{ flex: 1, padding: '8px 10px', border: '1px solid #ccc', borderRadius: 8 }}
            />
            <button onClick={send} disabled={loading} style={{ padding: '8px 12px', borderRadius: 8, background: '#2f6db2', color: '#fff', border: 'none' }}>Send</button>
            <button onClick={clearLocal} disabled={loading} style={{ padding: '8px 12px', borderRadius: 8, background: '#888', color: '#fff', border: 'none' }}>Clear</button>
          </div>
        </div>
      )}
    </div>
  );
};

export default ChatbotWidget;
