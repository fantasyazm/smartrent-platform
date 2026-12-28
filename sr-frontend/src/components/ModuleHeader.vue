<template>
  <div class="module-header">
    <img v-if="iconSrc" :src="iconSrc" class="module-header__icon" alt="" />
    <span class="module-header__title">{{ title }}</span>
  </div>
</template>

<script setup>
import { moduleIcons } from './moduleIcons'

const props = defineProps({
  title: { type: String, default: '' },
  name: { type: String, default: '' }
})

const iconSrc = moduleIcons[props.name] || ''
</script>

<style scoped>
.module-header {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 16px;
  padding: 10px 14px;
  background: linear-gradient(90deg, #ecf5ff 0%, #f7fbff 100%);
  border: 1px solid #e4eefb;
  border-radius: 8px;
}
.module-header__icon {
  width: 28px;
  height: 28px;
  object-fit: contain;
}
.module-header__title {
  font-size: 17px;
  font-weight: 600;
  color: #1f2d3d;
  letter-spacing: 1px;
}
</style>
