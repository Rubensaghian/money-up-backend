-- Sessions are now keyed by user id. Signed-in sessions keyed by username are dead: everyone logs in once.
DELETE FROM app.spring_session WHERE principal_name IS NOT NULL;
