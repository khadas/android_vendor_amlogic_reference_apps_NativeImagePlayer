/******************************************************************
 *
 *Copyright (C) 2012  Amlogic, Inc.
 *
 *Licensed under the Apache License, Version 2.0 (the "License");
 *you may not use this file except in compliance with the License.
 *You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 *Unless required by applicable law or agreed to in writing, software
 *distributed under the License is distributed on an "AS IS" BASIS,
 *WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *See the License for the specific language governing permissions and
 *limitations under the License.
 ******************************************************************/

#include <android-base/properties.h>
#include "Debug.h"

#define PROP_DUMP_IMAGE "debug.image_player.dump_image"
#define PROP_IMAGE_TRANSFORM_USE_LIBYUV "debug.imageplayer.libyuv"
#define PROP_IMAGE_TRANSFORM_USE_FULL_RANGE "debug.image_player.use_full_range"

const bool Debug::useLibYUV = android::base::GetBoolProperty(PROP_IMAGE_TRANSFORM_USE_LIBYUV, true);
const bool Debug::useFullRange = android::base::GetBoolProperty(PROP_IMAGE_TRANSFORM_USE_FULL_RANGE, false);
const bool Debug::dumpImage = android::base::GetBoolProperty(PROP_DUMP_IMAGE, false);

