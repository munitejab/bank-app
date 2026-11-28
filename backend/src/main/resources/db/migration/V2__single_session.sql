-- One active session per user: the id of the current session. NULL = signed out.
-- Tokens carry this id; a newer login replaces it, which invalidates every older token.
ALTER TABLE users ADD COLUMN session_id UUID;
