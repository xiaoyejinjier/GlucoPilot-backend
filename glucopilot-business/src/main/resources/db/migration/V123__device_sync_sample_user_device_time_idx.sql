-- 统计页按用户+设备+时间查询血糖同步快照。
ALTER TABLE device_sync_sample
  ADD KEY idx_dss_user_device_time (user_id, device_id, recorded_at);
