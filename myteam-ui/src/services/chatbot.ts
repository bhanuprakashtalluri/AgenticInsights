export type ChatMessage = { role: 'user' | 'bot'; text: string; at?: string };

export async function sendChatMessage(message: string) {
  const res = await fetch('/api/chatbot/message', {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
    },
    body: JSON.stringify({ message }),
    credentials: 'include',
  });
  if (!res.ok) throw new Error('Chatbot API error');
  return res.json();
}

export async function getChatHistory() {
  const res = await fetch('/api/chatbot/history', { credentials: 'include' });
  if (!res.ok) throw new Error('Chatbot history error');
  return res.json();
}
