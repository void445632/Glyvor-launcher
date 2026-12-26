/**
 * Created by: artDev
 * Copyright (c) 2025 artDev, SerpentSpirale, CADIndie.
 * For use under LGPL-3.0
 */

#include "unordered_map/unordered_map.h"
#include "vgpu_shaderconv/shaderconv.h"
#include "glsl_optimizer/src/code/c_wrapper.h"
#include <GLES3/gl3.h>
#include <string.h>
#include <stdio.h>
#include <stdlib.h>
#include <stdint.h>
#include <pthread.h>
#include "string_utils.h"
#include "egl.h"
#include "proc.h"

typedef struct {
    GLenum shader_type;
    const GLchar* source;
} shader_info_t;

typedef struct {
    GLuint frag_shader;
    GLchar* colorbindings[MAX_DRAWBUFFERS];
} program_info_t;

#define SHADER_SOURCE_CACHE_ENTRIES 64
#define SHADER_SOURCE_CACHE_MAX_BYTES (4u * 1024u * 1024u)

typedef struct {
    uint64_t hash;
    GLenum shader_type;
    GLint target_version;
    char* source;
    size_t source_len;
    char* converted;
    size_t converted_len;
    uint64_t last_used;
} shader_source_cache_entry_t;

static pthread_mutex_t shader_source_cache_mutex = PTHREAD_MUTEX_INITIALIZER;
static shader_source_cache_entry_t shader_source_cache[SHADER_SOURCE_CACHE_ENTRIES];
static size_t shader_source_cache_bytes;
static uint64_t shader_source_cache_clock;

static uint64_t shader_source_hash(const char* source, size_t source_len,
                                   GLenum shader_type, GLint target_version) {
    uint64_t hash = UINT64_C(14695981039346656037);
    const uint64_t prime = UINT64_C(1099511628211);
    const unsigned char* bytes = (const unsigned char*)source;

    for (size_t i = 0; i < source_len; ++i) {
        hash ^= bytes[i];
        hash *= prime;
    }
    hash ^= (uint64_t)shader_type;
    hash *= prime;
    hash ^= (uint64_t)(uint32_t)target_version;
    hash *= prime;
    return hash;
}

static void shader_source_cache_remove(shader_source_cache_entry_t* entry) {
    if (entry->source == NULL) return;
    size_t bytes = entry->source_len + entry->converted_len + 2;
    if (shader_source_cache_bytes >= bytes) shader_source_cache_bytes -= bytes;
    else shader_source_cache_bytes = 0;
    free(entry->source);
    free(entry->converted);
    memset(entry, 0, sizeof(*entry));
}

/*
 * The GLSL converter is a process-wide singleton. Serialize conversions and
 * cache repeated source translations. The cache is bounded and process-local:
 * the GLES driver still compiles every GL shader object.
 */
static char* optimize_shader_cached(const char* source, GLenum shader_type,
                                    GLint target_version) {
    size_t source_len = strlen(source);
    uint64_t hash = shader_source_hash(source, source_len, shader_type, target_version);
    const char* enable_cache = getenv("LTW_ENABLE_SHADER_SOURCE_CACHE");
    const char* disable_cache = getenv("LTW_DISABLE_SHADER_SOURCE_CACHE");

    /*
     * Keep the original LTW conversion path as the default. The cache adds
     * hashing, allocation, and a process-wide lock; enable it only for
     * controlled A/B testing on a device where it has shown a net benefit.
     */
    if (enable_cache == NULL || enable_cache[0] != '1' ||
        (disable_cache != NULL && disable_cache[0] == '1')) {
        return optimize_shader((char*)source, shader_type, 460, target_version);
    }

    pthread_mutex_lock(&shader_source_cache_mutex);

    if (disable_cache == NULL || disable_cache[0] != '1') {
        for (size_t i = 0; i < SHADER_SOURCE_CACHE_ENTRIES; ++i) {
            shader_source_cache_entry_t* entry = &shader_source_cache[i];
            if (entry->source == NULL || entry->hash != hash ||
                entry->shader_type != shader_type ||
                entry->target_version != target_version ||
                entry->source_len != source_len ||
                memcmp(entry->source, source, source_len) != 0) {
                continue;
            }

            char* copy = malloc(entry->converted_len + 1);
            if (copy != NULL) {
                memcpy(copy, entry->converted, entry->converted_len + 1);
                entry->last_used = ++shader_source_cache_clock;
                pthread_mutex_unlock(&shader_source_cache_mutex);
                return copy;
            }

            /* Cache-copy allocation failed: fall back to a fresh conversion. */
            break;
        }
    }

    char* converted = optimize_shader((char*)source, shader_type, 460, target_version);
    if (converted == NULL) {
        pthread_mutex_unlock(&shader_source_cache_mutex);
        return converted;
    }

    size_t converted_len = strlen(converted);
    if (source_len > SHADER_SOURCE_CACHE_MAX_BYTES - 2 ||
        converted_len > SHADER_SOURCE_CACHE_MAX_BYTES - source_len - 2) {
        pthread_mutex_unlock(&shader_source_cache_mutex);
        return converted;
    }

    char* source_copy = malloc(source_len + 1);
    char* converted_copy = malloc(converted_len + 1);
    if (source_copy == NULL || converted_copy == NULL) {
        free(source_copy);
        free(converted_copy);
        pthread_mutex_unlock(&shader_source_cache_mutex);
        return converted;
    }
    memcpy(source_copy, source, source_len + 1);
    memcpy(converted_copy, converted, converted_len + 1);

    size_t required_bytes = source_len + converted_len + 2;
    while (shader_source_cache_bytes > SHADER_SOURCE_CACHE_MAX_BYTES - required_bytes) {
        shader_source_cache_entry_t* oldest = NULL;
        for (size_t i = 0; i < SHADER_SOURCE_CACHE_ENTRIES; ++i) {
            shader_source_cache_entry_t* entry = &shader_source_cache[i];
            if (entry->source != NULL &&
                (oldest == NULL || entry->last_used < oldest->last_used)) {
                oldest = entry;
            }
        }
        if (oldest == NULL) break;
        shader_source_cache_remove(oldest);
    }

    shader_source_cache_entry_t* slot = NULL;
    for (size_t i = 0; i < SHADER_SOURCE_CACHE_ENTRIES; ++i) {
        if (shader_source_cache[i].source == NULL) {
            slot = &shader_source_cache[i];
            break;
        }
    }
    if (slot == NULL) {
        slot = &shader_source_cache[0];
        for (size_t i = 1; i < SHADER_SOURCE_CACHE_ENTRIES; ++i) {
            if (shader_source_cache[i].last_used < slot->last_used) {
                slot = &shader_source_cache[i];
            }
        }
        shader_source_cache_remove(slot);
    }

    slot->hash = hash;
    slot->shader_type = shader_type;
    slot->target_version = target_version;
    slot->source = source_copy;
    slot->source_len = source_len;
    slot->converted = converted_copy;
    slot->converted_len = converted_len;
    slot->last_used = ++shader_source_cache_clock;
    shader_source_cache_bytes += required_bytes;

    pthread_mutex_unlock(&shader_source_cache_mutex);
    return converted;
}

static size_t shader_source_segment_length(GLsizei index, const GLchar* const* strings,
                                           const GLint* lengths) {
    if (strings[index] == NULL) return 0;
    if (lengths == NULL || lengths[index] < 0) return strlen(strings[index]);
    return (size_t)lengths[index];
}

GLuint glCreateProgram(void) {
    if(!current_context) return 0;
    GLuint phys_program = es3_functions.glCreateProgram();
    if(phys_program == 0) return phys_program;
    program_info_t *prog_info = calloc(1, sizeof(program_info_t));
    if(prog_info == NULL) {
        printf("LTWShdrWp: failed to allocate program_info\n");
        abort();
    }
    unordered_map_put(current_context->program_map, (void*)phys_program, prog_info);
    return phys_program;
}

void glDeleteProgram(GLuint program) {
    if(!current_context) return;
    es3_functions.glDeleteProgram(program);
    program_info_t *old_programinfo = unordered_map_remove(current_context->program_map, (void*)program);
    if(old_programinfo == NULL) return;
    for(GLuint i = 0; i < MAX_DRAWBUFFERS; i++) {
        const GLchar* binding = old_programinfo->colorbindings[i];
        if(binding != NULL) free((void*)binding);
    }
    free(old_programinfo);
}

void glAttachShader( 	GLuint program,
                        GLuint shader) {
    if(!current_context) return;
    es3_functions.glAttachShader(program, shader);
    program_info_t* program_info = unordered_map_get(current_context->program_map, (void*)program);
    shader_info_t* shader_info = unordered_map_get(current_context->shader_map, (void*)shader);
    if(program_info == NULL || shader_info == NULL || shader_info->shader_type != GL_FRAGMENT_SHADER) return;
    program_info->frag_shader = shader;
}

void glBindFragDataLocation( 	GLuint program,
                                GLuint colorNumber,
                                const char * name) {
    if(!current_context) return;
    program_info_t *program_info = unordered_map_get(current_context->program_map, (void*)program);
    if(program_info == NULL || colorNumber >= MAX_DRAWBUFFERS) return;
    // Insert binding name at the specific index
    GLchar** pname = &program_info->colorbindings[colorNumber];
    if(asprintf(pname, "%s", name) == -1) {
        *pname = NULL;
    }
}

void glGetShaderiv(GLuint shader, GLuint pname, GLint* params) {
    if(!current_context) return;
    shader_info_t* shader_info = unordered_map_get(current_context->shader_map, (void*)shader);
    if(shader_info != NULL && shader_info->shader_type == GL_FRAGMENT_SHADER && pname == GL_COMPILE_STATUS) {
        // HACK: ignore compile results for frag shaders, as some drivers may not compile them without explicit fragouts
        // (which we add at link-time)
        *params = GL_TRUE;
        return;
    }
    es3_functions.glGetShaderiv(shader, pname, params);
}

static void insert_fragout_pos(char* source, int* size, const char* name, GLuint pos) {
    char src_string[256] = { 0 };
    char dst_string[256] = { 0 };
    snprintf(src_string, sizeof(src_string), "/* LTW INSERT LOCATION %s LTW */", name);
    snprintf(dst_string, sizeof(dst_string), "layout(location = %u) ", pos);
    gl4es_inplace_replace_simple(source, size, src_string, dst_string);
}

void glLinkProgram(GLuint program) {
    if(!current_context) return;
    program_info_t* program_info = unordered_map_get(current_context->program_map, (void*)program);
    if(program_info == NULL || program_info->frag_shader == 0) {
        // Don't have any fragment shader to patch the locations in, fall through.
        goto fallthrough;
    }
    shader_info_t *shader = unordered_map_get(current_context->shader_map, (void*)program_info->frag_shader);
    if(shader == NULL) {
        printf("LTWShdrWp: failed to patch frag data location due to missing shader info\n");
        goto fallthrough;
    }
    int nsrc_size = (int)(strlen(shader->source) + 1);
    char* new_source = malloc(nsrc_size);
    memcpy(new_source, shader->source, nsrc_size);
    bool changesMade = false;
    for(GLuint i = 0; i < MAX_DRAWBUFFERS; i++) {
        const char* colorbind = program_info->colorbindings[i];
        if(colorbind == NULL) continue;
        insert_fragout_pos(new_source, &nsrc_size, colorbind, i);
        changesMade = true;
    }
    if(!changesMade) {
        free(new_source);
        goto fallthrough;
    }else {
        //printf("\n\n\nShader Result POST PATCH\n%s\n\n\n", new_source);
    }
    const GLchar* const_source = (const GLchar*)new_source;
    GLuint patched_shader = es3_functions.glCreateShader(GL_FRAGMENT_SHADER);
    if(patched_shader == 0) {
        free(new_source);
        printf("LTWShdrWp: failed to initialize patched shader\n");
        goto fallthrough;
    }
    es3_functions.glShaderSource(patched_shader, 1, &const_source, NULL);
    es3_functions.glCompileShader(patched_shader);
    GLint compileStatus;
    es3_functions.glGetShaderiv(patched_shader, GL_COMPILE_STATUS, &compileStatus);
    if(compileStatus != GL_TRUE) {
        GLint logSize;
        es3_functions.glGetShaderiv(patched_shader, GL_INFO_LOG_LENGTH, &logSize);
        GLchar log[logSize];
        es3_functions.glGetShaderInfoLog(patched_shader, logSize, NULL, log);
        printf("LTWShdrWp: failed to compile patched fragment shader, using default. Log:\n\n%s\n\n", log);
        es3_functions.glDeleteShader(patched_shader);
        free(new_source);
        goto fallthrough;
    }
    free(new_source);
    es3_functions.glDetachShader(program, program_info->frag_shader);
    es3_functions.glAttachShader(program, patched_shader);
    es3_functions.glLinkProgram(program);
    es3_functions.glDeleteShader(patched_shader);
    return;
    fallthrough:
    es3_functions.glLinkProgram(program);
}

GLuint glCreateShader(GLenum shaderType) {
    if(!current_context) return 0;
    GLuint phys_shader = es3_functions.glCreateShader(shaderType);
    if(phys_shader == 0) return 0;
    shader_info_t* info_struct = calloc(1, sizeof(shader_info_t));
    if(info_struct == NULL) {
        printf("LTWShdrWp: failed to allocate shader_info\n");
        abort();
    }
    info_struct->shader_type = shaderType;
    unordered_map_put(current_context->shader_map, (void*)phys_shader, info_struct);
    return phys_shader;
}

void glDeleteShader(GLuint shader) {
    if(!current_context) return;
    es3_functions.glDeleteShader(shader);
    shader_info_t * old_shaderinfo = unordered_map_remove(current_context->shader_map, (void*)shader);
    if(old_shaderinfo == NULL) return;
    if(old_shaderinfo->source != NULL) free((void*)old_shaderinfo->source);
    free(old_shaderinfo);
}

void glShaderSource(GLuint shader, GLsizei count, const GLchar *const*string, const GLint *length) {
    if(!current_context) return;
    shader_info_t* shader_info = unordered_map_get(current_context->shader_map, (void*)shader);
    if(shader_info == NULL) {
        printf("LTWShdrWp: shader_info missing for shader %u\n", shader);
        es3_functions.glShaderSource(shader, count, string, length);
        return;
    }

    if (count <= 0 || string == NULL) {
        es3_functions.glShaderSource(shader, count, string, length);
        return;
    }

    size_t target_length = 0;
    for (GLsizei i = 0; i < count; ++i) {
        size_t part_length = shader_source_segment_length(i, string, length);
        if (part_length > SIZE_MAX - target_length - 1) {
            es3_functions.glShaderSource(shader, count, string, length);
            return;
        }
        target_length += part_length;
    }

    GLchar* target_string = malloc(target_length + 1);
    if (target_string == NULL) {
        es3_functions.glShaderSource(shader, count, string, length);
        return;
    }

    size_t offset = 0;
    for (GLsizei i = 0; i < count; ++i) {
        size_t part_length = shader_source_segment_length(i, string, length);
        if (part_length != 0) memcpy(&target_string[offset], string[i], part_length);
        offset += part_length;
    }
    target_string[target_length] = 0;

    GLchar* new_source = optimize_shader_cached(target_string, shader_info->shader_type,
                                                current_context->shader_version);
    if(shader_info->source != NULL) free((void*)shader_info->source);
    if(!new_source) {
        printf("LTWShdrWp: failed to convert&optimize shader %u, skipping\n", shader);
        goto end;
    } else {
        shader_info->source = new_source;
    }
    es3_functions.glShaderSource(shader, 1, &shader_info->source, 0);
    end:
    free(target_string);
}

void glMaxShaderCompilerThreadsARB(GLuint count) {
    if (!current_context || !current_context->parallel_shader_compile ||
        current_context->max_shader_compiler_threads == NULL) {
        return;
    }
    current_context->max_shader_compiler_threads(count);
}

GLint glGetUniformLocation(GLuint program, const GLchar* name) {
    if(!current_context || !name) return -1;
    GLint location = es3_functions.glGetUniformLocation(program, name);
    if(location != -1) return location;
    // If we couldn't find a uniform we might have hit the renamed variable name. Let's check
    char new_name[512];
    snprintf(new_name, sizeof(new_name), "ltw_%s", name);
    return es3_functions.glGetUniformLocation(program, new_name);
}

GLint glGetUniformLocationARB(GLuint program, const GLchar* name) {
    return glGetUniformLocation(program, name);
}
