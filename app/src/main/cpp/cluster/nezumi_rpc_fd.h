#pragma once

bool nezumi_rpc_is_local_stream(int fd);
bool nezumi_rpc_register_fd(int endpoint, int fd);
void nezumi_rpc_cancel_fd(int endpoint);
