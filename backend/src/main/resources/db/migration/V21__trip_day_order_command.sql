-- ROUTE-ORDER-001: reordering one schedule day in a single command (route tidy-up) reuses the trip command ledger.
ALTER TABLE trip_command_execution DROP CONSTRAINT trip_command_type_valid;
ALTER TABLE trip_command_execution ADD CONSTRAINT trip_command_type_valid CHECK (command_type IN (
    'UPDATE_TRIP_V1', 'UPDATE_MEMBER_ROLE_V1', 'REMOVE_MEMBER_V1', 'LEAVE_TRIP_V1',
    'ISSUE_TRIP_INVITE_V1', 'REVOKE_TRIP_INVITE_V1', 'JOIN_TRIP_V1', 'DELETE_TRIP_V1',
    'SET_TRIP_COVER_V1', 'REMOVE_TRIP_COVER_V1', 'PLACE_TRIP_ITEM_V1', 'REMOVE_TRIP_ITEM_V1', 'ORDER_TRIP_DAY_V1'
));
