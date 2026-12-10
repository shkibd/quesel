// The bergamot service shared by every model the C API opens (bergamot_c.cpp).
#pragma once

#include <memory>
#include <mutex>

#include "translator/service.h"

namespace {

using marian::bergamot::AsyncService;

// One service for every open model, as bergamot intends (a service holds many models). Each
// service registers marian's process-wide loggers ("general", "valid") and drops them when it
// shuts down, so a second live service failed with "logger with name 'general' already exists":
// a pivot route (Polish -> English -> another language) or a model still cached from an earlier
// language could not load. The service lives while a model does; [serviceMutex] also covers the
// last release, so its loggers are gone before the next service registers them again.
std::mutex serviceMutex;
std::weak_ptr<AsyncService> sharedService;

// The open service, or a new one with [workers] threads. A later model shares the first one's
// workers: the app always asks for one.
std::shared_ptr<AsyncService> acquireService(size_t workers) {
  std::lock_guard<std::mutex> lock(serviceMutex);
  std::shared_ptr<AsyncService> service = sharedService.lock();
  if (!service) {
    AsyncService::Config serviceConfig;
    serviceConfig.numWorkers = workers;
    serviceConfig.cacheSize = 0;
    service = std::make_shared<AsyncService>(serviceConfig);
    sharedService = service;
  }
  return service;
}

void releaseService(std::shared_ptr<AsyncService> &service) {
  std::lock_guard<std::mutex> lock(serviceMutex);
  service.reset();  // the last one joins the worker threads and drops the loggers
}

}  // namespace
